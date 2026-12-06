import javax.swing.*;
import javax.swing.border.AbstractBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.metal.MetalLookAndFeel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.io.InputStream;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The launcher's look: the dark greys of Patchbay's own window (its PatchbayStyle), Bitwig's orange
 * as the accent, red for what is waiting (updates, as macOS shows them), Inter and JetBrains Mono
 * (bundled), thin frames with small corners.
 */
public final class Theme {
    private Theme() { }

    // The palette: dark is Minimal Dark; light is the same look on Bitwig-like soft greys (only the colours differ). Set by palette() before any window is built.
    static Color TITLE, FRAME, HEAD, WELL, LINE, HAIR, TEXT, STRONG, SOFT, MUTED, DIM, FAULT, FAULT_TEXT, DANGER_HOVER, DISABLED;
    /** Bitwig's orange: the accent for everything you can do (ticks, the main button of a section, selection). */
    static Color ACCENT, ACCENT_INK, ACCENT_SEL, ACCENT_SOFT;
    /** The button that starts Patchbay. */
    static Color START, START_INK;
    /** Something waiting for you: the count on a tab, "update" in a list (as macOS marks updates). */
    static Color BADGE, UPDATE;
    static Color CONTROL, CONTROL_HOVER, EDGE, NAV_ON;
    private static boolean light;

    static { palette(false); }

    /** macOS "Reduce motion": read once in the background; until it is known, and off the Mac, things move. */
    private static volatile boolean still;
    static {
        if (System.getProperty("os.name", "").startsWith("Mac")) {
            Thread t = new Thread(() -> {
                try {
                    Process p = new ProcessBuilder("defaults", "read", "com.apple.universalaccess", "reduceMotion").redirectErrorStream(true).start();
                    still = new String(p.getInputStream().readAllBytes()).trim().equals("1");
                } catch (Exception ignored) { } // unreadable: keep the motion
            }, "reduce-motion");
            t.setDaemon(true);
            t.start();
        }
    }

    /**
     * Runs step on the event thread with a progress from 0 to 1, eased out (quick start, soft stop), over ms; its timer
     * stops at 1, so nothing runs when idle. old (the last run of the same thing) is stopped first. With Reduce motion
     * the step gets 1 at once and null comes back.
     */
    static javax.swing.Timer animate(javax.swing.Timer old, int ms, java.util.function.DoubleConsumer step) {
        if (old != null) old.stop();
        if (still) { step.accept(1); return null; }
        long start = System.nanoTime();
        javax.swing.Timer t = new javax.swing.Timer(15, null);
        t.addActionListener(e -> {
            double p = Math.min(1, (System.nanoTime() - start) / 1e6 / ms);
            if (p >= 1) t.stop();
            step.accept(1 - Math.pow(1 - p, 3));
        });
        t.start();
        return t;
    }

    /** a, turning into b as t goes from 0 to 1. */
    static Color blend(Color a, Color b, double t) {
        if (t <= 0) return a;
        if (t >= 1) return b;
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t), (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
            (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t), (int) Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * t));
    }

    /** The row under the pointer and the one it just left, as their hover fades in and out (hoverRows). */
    private static final class RowHover { int row = -1, left = -1; double in = 1; javax.swing.Timer fading; }

    /** The table's rows light up under the pointer, fading in and out; their renderers paint rowFill. */
    static void hoverRows(JTable t) {
        RowHover h = new RowHover();
        t.putClientProperty(RowHover.class, h);
        java.awt.event.MouseAdapter m = new java.awt.event.MouseAdapter() {
            @Override public void mouseMoved(java.awt.event.MouseEvent e) { to(t.rowAtPoint(e.getPoint())); }
            @Override public void mouseExited(java.awt.event.MouseEvent e) { to(-1); }
            private void to(int r) {
                if (r == h.row) return;
                h.left = h.row;
                h.row = r;
                h.fading = animate(h.fading, 140, p -> { h.in = p; paintRow(t, h.left); paintRow(t, h.row); });
            }
        };
        t.addMouseMotionListener(m);
        t.addMouseListener(m);
        rehover(t, m);
    }

    /**
     * A hover kept from mouse moves goes stale when what is under a still pointer moves (a scroll, a refilter):
     * after each scroll of c's scroll pane and each change of its rows (a table), m hears where the pointer is now.
     * The returned task does it on demand (a list refreshed another way).
     */
    static Runnable rehover(JComponent c, java.awt.event.MouseAdapter m) {
        Runnable again = () -> {
            Point p = c.isShowing() ? c.getMousePosition() : null;
            long now = System.currentTimeMillis();
            if (p == null) m.mouseExited(new java.awt.event.MouseEvent(c, java.awt.event.MouseEvent.MOUSE_EXITED, now, 0, 0, 0, 0, false));
            else m.mouseMoved(new java.awt.event.MouseEvent(c, java.awt.event.MouseEvent.MOUSE_MOVED, now, 0, p.x, p.y, 0, false));
        };
        Runnable later = () -> SwingUtilities.invokeLater(again);
        javax.swing.event.ChangeListener scrolled = e -> later.run();
        Runnable hook = () -> {
            if (SwingUtilities.getAncestorOfClass(JViewport.class, c) instanceof JViewport v) { v.removeChangeListener(scrolled); v.addChangeListener(scrolled); }
        };
        hook.run();
        c.addHierarchyListener(e -> { if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.PARENT_CHANGED) != 0) hook.run(); });
        if (c instanceof JTable t) t.getModel().addTableModelListener(e -> later.run());
        return later;
    }

    private static void paintRow(JTable t, int r) {
        // a row painted alone during a page's fade would show at full strength; the fade repaints it each frame anyway
        for (Container a = t.getParent(); a != null; a = a.getParent()) if (a instanceof Fade f && f.shown < 1) return;
        if (r >= 0 && r < t.getRowCount()) t.repaint(0, r * t.getRowHeight(), t.getWidth(), t.getRowHeight());
    }

    /** A row's background: the selection, or the well lit as far as its hover has faded in. */
    static Color rowFill(JTable t, int r, boolean selected) {
        if (selected) return ACCENT_SEL;
        RowHover h = (RowHover) t.getClientProperty(RowHover.class);
        double lit = h == null ? 0 : r == h.row ? h.in : r == h.left ? 1 - h.in : 0;
        return blend(WELL, CONTROL, 0.6 * lit);
    }

    /** A panel whose content can fade in (a page, a details card, after a switch); it paints as any panel otherwise. */
    static class Fade extends JPanel {
        private double shown = 1;
        private javax.swing.Timer fading;
        Fade(LayoutManager layout) { super(layout); }
        /** Its content fades in from faint over 160 ms. */
        void fadeIn() {
            shown = 0.15;
            fading = animate(fading, 160, p -> { shown = 0.15 + 0.85 * p; repaint(); });
        }
        @Override protected void paintChildren(Graphics g) {
            if (shown >= 1) { super.paintChildren(g); return; }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setComposite(AlphaComposite.SrcOver.derive((float) shown));
            super.paintChildren(g2);
            g2.dispose();
        }
    }

    static boolean light() { return light; }

    /**
     * Dark is drawn as a rack unit: a black faceplate, engraved keys, one amber lamp colour for what is on or chosen,
     * and red only for what removes. Light keeps the flat look.
     */
    static boolean rack() { return false; } // 0.9.8's rack look gave way to Minimal Dark; its drawing code is unused

    /** The user's choice, kept in the launcher's settings: "light" or dark (the default). */
    static boolean lightChosen() { return "light".equals(I18n.setting("appearance")); }

    static void palette(boolean lightMode) {
        light = lightMode;
        if (!lightMode) {
            // Minimal Dark: near-black greys, white text, one orange accent
            TITLE = new Color(0x101010); FRAME = new Color(0x161616); HEAD = new Color(0x1D1D1D);
            WELL = new Color(0x121212); LINE = new Color(0x2A2A2A); HAIR = new Color(0x1E1E1E);
            TEXT = new Color(0xD9D9D9); STRONG = new Color(0xF5F5F5); SOFT = new Color(0xBDBDBD); MUTED = new Color(0x8A8A8A); DIM = new Color(0x4E4E4E);
            FAULT = new Color(0xFF453A); FAULT_TEXT = new Color(0xFF6A60); DANGER_HOVER = new Color(0x3A1A18); DISABLED = new Color(0x1D1D1D);
            ACCENT = new Color(0xFF5F1F); ACCENT_INK = new Color(0x101010); ACCENT_SEL = new Color(0x4A2414); ACCENT_SOFT = new Color(0xFF8A55);
            START = new Color(0xFF5F1F); START_INK = new Color(0x101010);
            BADGE = new Color(0xFF453A); UPDATE = new Color(0xFF5F1F);
            CONTROL = new Color(0x242424); CONTROL_HOVER = new Color(0x2E2E2E); EDGE = new Color(0x0A0A0A); NAV_ON = new Color(0x242424);
        } else {
            // Light: after a community mockup: cool blue-greys, white keys and fields, the canvas deepest, Bitwig's orange and its blue selection
            TITLE = new Color(0xF3F8FC); FRAME = new Color(0xEDF5FA); HEAD = new Color(0xF4F9FD);
            WELL = new Color(0xDBE4EC); LINE = new Color(0xAEB8C5); HAIR = new Color(0xCAD4DF);
            TEXT = new Color(0x3E4547); STRONG = new Color(0x262B2D); SOFT = new Color(0x4D5557); MUTED = new Color(0x5C6567); DIM = new Color(0xAEB8C5);
            FAULT = new Color(0xEE3224); FAULT_TEXT = new Color(0xC0261B); DANGER_HOVER = new Color(0xFBE1DE); DISABLED = new Color(0xE3EAF0);
            ACCENT = new Color(0xF15A25); ACCENT_INK = new Color(0x101010); ACCENT_SEL = new Color(0xBCE2F3); ACCENT_SOFT = new Color(0xB2410E);
            START = new Color(0xF15A25); START_INK = new Color(0x101010);
            BADGE = new Color(0xEE3224); UPDATE = new Color(0xB2410E);
            CONTROL = new Color(0xFFFFFF); CONTROL_HOVER = new Color(0xE4ECF3); EDGE = new Color(0xCAD4DF); NAV_ON = new Color(0xFFFFFF);
        }
    }

    /** Printed key and legend lettering: the font a step smaller and semibold, tracked out; drawn in capitals. */
    static Font engraved(Font f) {
        Font base = semibold != null ? semibold.deriveFont(Math.max(10f, f.getSize2D() - 1.5f)) : f.deriveFont(Font.BOLD, Math.max(10f, f.getSize2D() - 1.5f));
        return base.deriveFont(java.util.Map.of(java.awt.font.TextAttribute.TRACKING, 0.06f));
    }

    /** A colour for HTML in labels. */
    static String hex(Color c) { return String.format("#%06X", c.getRGB() & 0xFFFFFF); }

    private static Font regular, medium, semibold, mono;

    /** Loads the bundled fonts (Lato, JetBrains Mono); without them the system's faces stand in. */
    static void loadFonts() {
        regular = font("/fonts/Lato-Regular.ttf");
        medium = font("/fonts/Lato-Medium.ttf");
        semibold = font("/fonts/Lato-Semibold.ttf");
        mono = font("/fonts/JetBrainsMonoNL-Regular.ttf");
    }

    private static Font font(String resource) {
        try (InputStream in = Theme.class.getResourceAsStream(resource)) {
            if (in == null) return null;
            Font f = Font.createFont(Font.TRUETYPE_FONT, in);
            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(f);
            return f;
        } catch (Exception ex) {
            return null;
        }
    }

    static Font text(float size) { return regular != null ? regular.deriveFont(size) : new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(size)); }
    static Font medium(float size) { return medium != null ? medium.deriveFont(size) : text(size); }
    static Font bold(float size) { return semibold != null ? semibold.deriveFont(size) : new Font(Font.SANS_SERIF, Font.BOLD, Math.round(size)); }
    static Font mono(float size) { return mono != null ? mono.deriveFont(size) : new Font(Font.MONOSPACED, Font.PLAIN, Math.round(size)); }

    /**
     * The look is Swing's own, which copies and pastes with Ctrl; on macOS ⌘C, ⌘V, ⌘X, ⌘A and ⌘Z
     * do it too, in every text field.
     */
    static void macEditKeys(UIDefaults d) {
        int cmd = java.awt.event.InputEvent.META_DOWN_MASK;
        String[][] keys = { { "C", javax.swing.text.DefaultEditorKit.copyAction }, { "V", javax.swing.text.DefaultEditorKit.pasteAction },
            { "X", javax.swing.text.DefaultEditorKit.cutAction }, { "A", javax.swing.text.DefaultEditorKit.selectAllAction } };
        for (String map : new String[] { "TextField.focusInputMap", "FormattedTextField.focusInputMap", "PasswordField.focusInputMap",
            "TextArea.focusInputMap", "TextPane.focusInputMap", "EditorPane.focusInputMap" }) {
            if (!(d.get(map) instanceof InputMap im)) continue;
            for (String[] k : keys) im.put(KeyStroke.getKeyStroke(k[0].charAt(0), cmd), k[1]);
            // ⌘← / ⌘→ to the start and end of the line, as everywhere else on a Mac
            im.put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_LEFT, cmd), javax.swing.text.DefaultEditorKit.beginLineAction);
            im.put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_RIGHT, cmd), javax.swing.text.DefaultEditorKit.endLineAction);
        }
    }

    private static boolean editMenuOn;

    /** Right-click in any text field: Cut, Copy, Paste, Select all. */
    private static void editMenu() {
        if (editMenuOn || GraphicsEnvironment.isHeadless()) return;
        editMenuOn = true;
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            if (!(e instanceof java.awt.event.MouseEvent m) || !m.isPopupTrigger()
                || !(m.getComponent() instanceof javax.swing.text.JTextComponent t) || !t.isShowing()) return;
            boolean editable = t.isEditable() && t.isEnabled();
            boolean selected = t.getSelectionStart() != t.getSelectionEnd();
            String cmd = Platform.MAC ? "⌘" : "Ctrl+";
            JPopupMenu menu = menu();
            menu.add(item(PatchbayLauncher.t("Cut"), cmd + "X", editable && selected, t::cut));
            menu.add(item(PatchbayLauncher.t("Copy"), cmd + "C", selected, t::copy));
            menu.add(item(PatchbayLauncher.t("Paste"), cmd + "V", editable, t::paste));
            menu.addSeparator();
            menu.add(item(PatchbayLauncher.t("Select all"), cmd + "A", true, () -> { t.requestFocusInWindow(); t.selectAll(); }));
            menu.show(t, m.getX(), m.getY());
            m.consume();
        }, AWTEvent.MOUSE_EVENT_MASK);
    }

    /** Every right-click menu of the launcher: a small dark panel in Bitwig's menu look (a light one in light mode). */
    static JPopupMenu menu() {
        Color bg = light() ? FRAME : new Color(0x262626), edge = light() ? EDGE : new Color(0x3A3A3A);
        JPopupMenu menu = new JPopupMenu() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(bg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.setColor(edge);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                g2.dispose();
            }
            @Override public void addSeparator() {
                add(new JComponent() {
                    @Override public Dimension getPreferredSize() { return new Dimension(10, 9); }
                    @Override protected void paintComponent(Graphics g) { g.setColor(edge); g.fillRect(8, 4, getWidth() - 16, 1); }
                });
            }
        };
        menu.setOpaque(false);
        menu.setBackground(bg); // a menu past the window's edge opens in a square window of its own, filled with this
        menu.setBorder(new EmptyBorder(4, 4, 4, 4));
        return menu;
    }

    /** A menu's line: the words, a shortcut hint at the right (may be null), greyed when it cannot be used now. */
    static JMenuItem item(String words, String hint, boolean enabled, Runnable action) {
        JMenuItem item = new MenuLine(words, hint, null);
        item.setEnabled(enabled);
        item.addActionListener(e -> action.run());
        return item;
    }

    /** A menu's line that is on or off: a tick in front while on; the menu closes and changed gets the new state. */
    static JMenuItem tick(String words, boolean on, Consumer<Boolean> changed) {
        JMenuItem item = new MenuLine(words, null, on);
        item.addActionListener(e -> changed.accept(!on));
        return item;
    }

    /** A line that opens a further menu of these lines. */
    static JMenu submenu(String words, JMenuItem... lines) {
        JMenu sub = new JMenu(words) {
            @Override public Dimension getPreferredSize() { return MenuLine.size(this, getText(), "›"); }
            @Override protected void paintComponent(Graphics g) { MenuLine.paint(g, this, getText(), "›", null, isSelected()); }
        };
        sub.getPopupMenu().setBorder(new javax.swing.border.CompoundBorder(BorderFactory.createLineBorder(light() ? EDGE : new Color(0x3A3A3A)), new EmptyBorder(3, 3, 3, 3)));
        sub.getPopupMenu().setBackground(light() ? FRAME : new Color(0x262626));
        sub.setBorder(null);
        sub.setOpaque(false);
        for (JMenuItem line : lines) sub.add(line);
        return sub;
    }

    private static final class MenuLine extends JMenuItem {
        private final String hint;
        private final Boolean on;

        MenuLine(String words, String hint, Boolean on) {
            super(words);
            this.hint = hint;
            this.on = on;
            setOpaque(false); // it fills only while lit: opaque, the pixels of its last hover stayed until the whole menu repainted
        }

        static Dimension size(JComponent c, String words, String hint) {
            FontMetrics fm = c.getFontMetrics(text(13f));
            return new Dimension(28 + fm.stringWidth(words) + (hint == null ? 0 : 28 + c.getFontMetrics(hintFont(hint)).stringWidth(hint)) + 14, 24);
        }

        /** Lato has no ⌘: such a hint is drawn in the system's font, which has it. */
        static Font hintFont(String hint) {
            Font f = text(13f);
            return f.canDisplayUpTo(hint) < 0 ? f : new Font(Font.DIALOG, Font.PLAIN, 13);
        }

        static void paint(Graphics g, JComponent c, String words, String hint, Boolean on, boolean lit) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = c.getWidth(), h = c.getHeight();
            lit &= c.isEnabled();
            if (lit) { g2.setColor(ACCENT); g2.fillRoundRect(0, 0, w, h, 6, 6); }
            g2.setFont(text(13f));
            FontMetrics fm = g2.getFontMetrics();
            int base = (h + fm.getAscent() - fm.getDescent()) / 2;
            g2.setColor(!c.isEnabled() ? DIM : lit ? ACCENT_INK : TEXT);
            if (Boolean.TRUE.equals(on)) {
                g2.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[] { 9, 13, 20 }, new int[] { h / 2, h / 2 + 4, h / 2 - 4 }, 3);
            }
            g2.drawString(words, 28, base);
            if (hint != null) {
                if (!lit && c.isEnabled()) g2.setColor(MUTED);
                g2.setFont(hintFont(hint));
                g2.drawString(hint, w - 12 - g2.getFontMetrics().stringWidth(hint), base);
            }
            g2.dispose();
        }

        @Override public Dimension getPreferredSize() { return size(this, getText(), hint); }
        @Override protected void paintComponent(Graphics g) { paint(g, this, getText(), hint, on, isArmed()); }
    }

    /** Sets the look before any window is built. */
    private static boolean unhoverOn;

    /** A key that opened a dialog or file chooser never hears the pointer leave: its window going inactive unlights it. */
    private static void unhoverOnDeactivate() {
        if (unhoverOn) return;
        unhoverOn = true;
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            if (e.getID() == java.awt.event.WindowEvent.WINDOW_DEACTIVATED && e.getSource() instanceof Window w) unhover(w);
        }, AWTEvent.WINDOW_EVENT_MASK);
    }

    /**
     * Runs act on a left click, also when the pointer moved a few pixels between press and release:
     * Swing's mouseClicked is dropped on any move, and a press on a trackpad often moves it a pixel, so a click had to be repeated.
     */
    static void onClick(Component c, java.util.function.Consumer<java.awt.event.MouseEvent> act) {
        c.addMouseListener(new java.awt.event.MouseAdapter() {
            private Point down;
            @Override public void mousePressed(java.awt.event.MouseEvent e) { down = SwingUtilities.isLeftMouseButton(e) && !e.isPopupTrigger() ? e.getPoint() : null; }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) {
                Point d = down;
                down = null;
                if (d != null && SwingUtilities.isLeftMouseButton(e) && d.distance(e.getPoint()) <= 8 && c.contains(e.getPoint())) act.accept(e);
            }
        });
    }

    private static void unhover(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof AbstractButton b && b.getModel().isRollover()) b.getModel().setRollover(false);
            if (k instanceof Container in) unhover(in);
        }
    }

    static void install() {
        unhoverOnDeactivate();
        SPLITS.clear(); // panes of a window built before (language or appearance changed)
        try {
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (Exception ignored) { }
        UIDefaults d = UIManager.getDefaults();
        d.put("ClassLoader", Theme.class.getClassLoader());
        if (Platform.MAC) macEditKeys(d);
        editMenu();
        // the right-click menu in our colours, not Metal's light grey
        d.put("PopupMenu.background", FRAME);
        // the click that closes an open menu does only that, as on a Mac: on the key that opened it, it doesn't open it again
        d.put("PopupMenu.consumeEventOnClose", Boolean.TRUE);
        d.put("PopupMenu.border", new javax.swing.plaf.BorderUIResource(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(EDGE), new EmptyBorder(4, 0, 4, 0))));
        d.put("MenuItem.background", FRAME);
        d.put("MenuItem.foreground", TEXT);
        d.put("MenuItem.selectionBackground", ACCENT_SEL);
        d.put("MenuItem.selectionForeground", STRONG);
        d.put("MenuItem.disabledForeground", DIM);
        d.put("MenuItem.font", new FontUIResource(text(13f)));
        d.put("MenuItem.border", new javax.swing.plaf.BorderUIResource(new EmptyBorder(5, 12, 5, 24)));
        d.put("MenuItem.acceleratorForeground", MUTED);
        d.put("Separator.foreground", HAIR);
        d.put("Separator.background", FRAME);
        d.put("PopupMenuSeparator.foreground", HAIR);
        d.put("PopupMenuSeparator.background", FRAME);
        d.put("ButtonUI", FlatButtonUI.class.getName());
        d.put("ScrollBarUI", ThinScrollBarUI.class.getName());
        d.put("ComboBoxUI", FlatComboUI.class.getName());
        FontUIResource f = new FontUIResource(text(13f));
        for (String k : new String[] { "Label", "Button", "ComboBox", "TextField", "TextArea", "Table", "TableHeader",
            "OptionPane", "List", "CheckBox", "ToolTip", "ProgressBar", "OptionPane.message", "OptionPane.button", "EditorPane" })
            d.put(k.endsWith(".message") || k.endsWith(".button") ? k + "Font" : k + ".font", f);
        put(d, WELL, "Panel.background", "OptionPane.background", "Viewport.background", "ScrollPane.background",
            "Table.background", "SplitPane.background", "CheckBox.background", "TextArea.background", "EditorPane.background", "ProgressBar.background");
        put(d, TEXT, "Label.foreground", "Panel.foreground", "OptionPane.messageForeground", "Table.foreground", "CheckBox.foreground",
            "TextField.foreground", "PasswordField.foreground", "PasswordField.caretForeground", "TextArea.foreground", "ComboBox.foreground", "Button.foreground", "TextField.caretForeground",
            "ComboBox.selectionForeground", "Table.selectionForeground", "List.foreground", "List.selectionForeground", "ToolTip.foreground", "EditorPane.foreground");
        put(d, ACCENT_SEL, "Table.selectionBackground", "ComboBox.selectionBackground", "List.selectionBackground", "TextField.selectionBackground", "PasswordField.selectionBackground");
        put(d, CONTROL, "ComboBox.background", "ComboBox.buttonBackground", "List.background", "ToolTip.background");
        put(d, light ? CONTROL : TITLE, "TextField.background", "TextField.inactiveBackground", "PasswordField.background", "PasswordField.inactiveBackground");
        d.put("TextFieldUI", FieldUI.class.getName());
        d.put("PasswordFieldUI", SecretUI.class.getName());
        put(d, MUTED, "Label.disabledForeground", "ComboBox.disabledForeground", "TextField.inactiveForeground");
        put(d, HAIR, "Table.gridColor", "SplitPane.dividerFocusColor", "Separator.foreground");
        put(d, ACCENT, "ProgressBar.foreground", "ProgressBar.selectionBackground");
        put(d, CONTROL, "ComboBox.buttonShadow", "ComboBox.buttonHighlight", "ComboBox.buttonDarkShadow", "ComboBox.disabledBackground");
        d.put("ProgressBar.border", BorderFactory.createEmptyBorder());
        d.put("ProgressBar.selectionForeground", new ColorUIResource(ACCENT_INK));
        d.put("ComboBox.border", BorderFactory.createEmptyBorder(4, 8, 4, 4));
        d.put("TextField.border", new Round(4, LINE, new Insets(7, 10, 7, 10)));
        d.put("PasswordField.border", d.get("TextField.border"));
        d.put("ToolTip.border", BorderFactory.createEmptyBorder(6, 8, 6, 8));
        d.put("ScrollPane.border", BorderFactory.createEmptyBorder());
        d.put("SplitPane.border", BorderFactory.createEmptyBorder());
        d.put("SplitPaneDivider.border", BorderFactory.createEmptyBorder());
        d.put("CheckBox.icon", new CheckIcon());
        d.put("Table.focusCellHighlightBorder", BorderFactory.createEmptyBorder());
        d.put("List.focusCellHighlightBorder", BorderFactory.createEmptyBorder(2, 8, 2, 8));
    }

    private static void put(UIDefaults d, Color c, String... keys) {
        for (String k : keys) d.put(k, new ColorUIResource(c));
    }

    // ---------- buttons ----------

    /** primary (accent), secondary (grey), start (starts Patchbay), nav (tabs), danger (outlined red). A client property "badge" (Integer) adds a red count. */
    static JButton button(String text, String kind) {
        JButton b = new JButton(text);
        b.putClientProperty("kind", kind);
        b.updateUI();
        return b;
    }

    public static final class FlatButtonUI extends BasicButtonUI {
        public static ComponentUI createUI(JComponent c) { return new FlatButtonUI(); }

        private static String kind(AbstractButton b) {
            Object k = b.getClientProperty("kind");
            return k == null ? "secondary" : k.toString();
        }

        @Override protected void installDefaults(AbstractButton b) {
            super.installDefaults(b);
            String k = kind(b);
            b.setOpaque(false);
            b.setContentAreaFilled(false);
            b.setFocusPainted(false);
            b.setRolloverEnabled(true);
            b.setRequestFocusEnabled(false); // a click doesn't leave the focus ring on the key; Tab still reaches it
            b.setBorder(new EmptyBorder(0, 14, 0, 14));
            b.setFont(k.equals("primary") || k.equals("start") ? bold(13f) : text(13f));
            b.setHorizontalAlignment(SwingConstants.CENTER);
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        /** The width a red count adds to its key: the pill and a margin, wider for two digits. */
        static int badgeRoom(JComponent c, int n) { return Math.max(18, c.getFontMetrics(bold(11f)).stringWidth(String.valueOf(n)) + 10) + 8; }

        @Override public Dimension getPreferredSize(JComponent c) {
            Dimension d = super.getPreferredSize(c);
            String k = kind((AbstractButton) c);
            int h = k.equals("nav") ? 30 : 32;
            if (Boolean.TRUE.equals(c.getClientProperty("small"))) h = 28;
            if (Boolean.TRUE.equals(c.getClientProperty("compact"))) h = 24; // the keys in the window's title bar, level with the system's buttons
            int w = d.width + (c.getClientProperty("badge") instanceof Integer n && n > 0 && !Boolean.TRUE.equals(c.getClientProperty("iconOnly")) ? badgeRoom(c, n) : 0);
            if (rack() && !k.equals("plain")) {
                AbstractButton b = (AbstractButton) c;
                String text = b.getText() == null ? "" : b.getText();
                w += c.getFontMetrics(engraved(b.getFont())).stringWidth(text.toUpperCase(Locale.ROOT)) - c.getFontMetrics(b.getFont()).stringWidth(text);
                if (k.equals("start")) { w += 18; h = 40; }
                else if (h == 32) h = 34;
            }
            return new Dimension(w, h);
        }

        @Override public void paint(Graphics g, JComponent c) {
            AbstractButton b = (AbstractButton) c;
            ButtonModel m = b.getModel();
            String k = kind(b);
            if (k.equals("plain")) return;
            boolean on = Boolean.TRUE.equals(b.getClientProperty("current"));
            if (rack()) { paintKey(g, b, k, on); super.paint(g, c); return; }
            Color bg = switch (k) {
                case "primary" -> !b.isEnabled() ? CONTROL : m.isPressed() ? ACCENT.darker() : m.isRollover() ? ACCENT.brighter() : ACCENT;
                case "start" -> !b.isEnabled() ? CONTROL : m.isPressed() ? START.darker() : m.isRollover() ? START.brighter() : START;
                case "nav" -> on ? (c.getParent() instanceof TabStrip ? null : NAV_ON) : m.isRollover() ? FRAME : null; // a strip draws its own sliding pill
                case "link" -> null; // words alone, brighter under the pointer
                case "danger" -> !b.isEnabled() ? DISABLED : m.isRollover() ? DANGER_HOVER : CONTROL;
                default -> !b.isEnabled() ? DISABLED : m.isPressed() ? LINE : m.isRollover() ? CONTROL_HOVER : CONTROL;
            };
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (bg != null) {
                g2.setColor(bg);
                int arc = c.getHeight();
                g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), arc, arc);
            }
            if (b.isFocusOwner()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(1, 1, c.getWidth() - 3, c.getHeight() - 3, c.getHeight() - 3, c.getHeight() - 3);
            }
            if (c.getClientProperty("badge") instanceof Integer n && n > 0 && Boolean.TRUE.equals(c.getClientProperty("iconOnly"))) {
                g2.setColor(BADGE); // an icon key has no room for a count: a dot on its top right corner
                g2.fillOval(c.getWidth() - 11, 4, 8, 8);
            } else if (c.getClientProperty("badge") instanceof Integer n && n > 0) {
                String s = String.valueOf(n);
                g2.setFont(bold(11f));
                FontMetrics fm = g2.getFontMetrics();
                int w = Math.max(18, fm.stringWidth(s) + 10), x = c.getWidth() - w - 12, y = (c.getHeight() - 18) / 2;
                g2.setColor(BADGE);
                g2.fillRoundRect(x, y, w, 18, 18, 18);
                g2.setColor(Color.WHITE);
                g2.drawString(s, x + (w - fm.stringWidth(s)) / 2, y + (18 + fm.getAscent() - fm.getDescent()) / 2);
            }
            g2.dispose();
            super.paint(g, c);
        }

        /**
         * A rack key: a dark cap lit from above (a light top edge, a black edge and a short shadow under it), pressed in
         * while held; the chosen tab sits pressed in with an amber ring; Start carries a lit lamp.
         */
        private static void paintKey(Graphics g, AbstractButton b, String k, boolean on) {
            ButtonModel m = b.getModel();
            int w = b.getWidth(), h = b.getHeight();
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            boolean in = on || (m.isPressed() && m.isArmed());
            boolean lifted = !in && b.isEnabled();
            Color top = !b.isEnabled() ? new Color(0x1C1D1F) : in ? new Color(0x161718) : m.isRollover() ? new Color(0x36383C) : new Color(0x2C2E31);
            Color bottom = !b.isEnabled() ? new Color(0x18191B) : in ? new Color(0x111213) : m.isRollover() ? new Color(0x232427) : new Color(0x1B1C1E);
            if (k.equals("start") && b.isEnabled() && !in) { top = top.brighter(); bottom = new Color(0x232427); }
            g2.setPaint(new GradientPaint(0, 0, top, 0, h - 2, bottom));
            g2.fillRoundRect(0, 0, w, h - 2, 6, 6);
            g2.setColor(new Color(0x050505));
            g2.drawRoundRect(0, 0, w - 1, h - 3, 6, 6);
            if (lifted) {
                g2.setColor(new Color(255, 255, 255, 36)); // the light edge on top
                g2.drawLine(3, 1, w - 4, 1);
                g2.setColor(new Color(0, 0, 0, 200)); // the short shadow under the cap
                g2.drawLine(2, h - 2, w - 3, h - 2);
                g2.drawLine(3, h - 1, w - 4, h - 1);
            } else if (in) {
                g2.setColor(new Color(0, 0, 0, 160));
                g2.drawLine(2, 1, w - 3, 1);
            }
            if (on || (k.equals("primary") && b.isEnabled())) {
                g2.setColor(new Color(ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue(), on ? 110 : 120));
                g2.drawRoundRect(1, 1, w - 3, h - 5, 5, 5);
            }
            if (k.equals("start")) { // the lamp
                int d = 9, x = 16, y = (h - 2 - d) / 2;
                if (b.isEnabled()) {
                    g2.setColor(new Color(ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue(), 60));
                    g2.fillOval(x - 4, y - 4, d + 8, d + 8);
                    g2.setColor(ACCENT);
                } else g2.setColor(new Color(0x2A2B2D));
                g2.fillOval(x, y, d, d);
            }
            if (b.isFocusOwner()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(1, 1, w - 3, h - 5, 5, 5);
            }
            if (b.getClientProperty("badge") instanceof Integer n && n > 0) {
                String s = String.valueOf(n);
                g2.setFont(bold(11f));
                FontMetrics fm = g2.getFontMetrics();
                int bw = Math.max(18, fm.stringWidth(s) + 10), x = w - bw - 10, y = (h - 2 - 18) / 2;
                g2.setColor(BADGE);
                g2.fillRoundRect(x, y, bw, 18, 18, 18);
                g2.setColor(Color.WHITE);
                g2.drawString(s, x + (bw - fm.stringWidth(s)) / 2, y + (18 + fm.getAscent() - fm.getDescent()) / 2);
            }
            g2.dispose();
        }

        @Override protected void paintText(Graphics g, AbstractButton b, Rectangle r, String text) {
            String k = kind(b);
            boolean on = Boolean.TRUE.equals(b.getClientProperty("current"));
            if (rack()) {
                Color fg = !b.isEnabled() ? DIM : on || k.equals("primary") ? ACCENT : k.equals("danger") ? FAULT : k.equals("start") ? STRONG : SOFT;
                Graphics2D g2 = (Graphics2D) g;
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON); // even tracking
                g2.setColor(fg);
                g2.setFont(engraved(b.getFont()));
                FontMetrics fm = g2.getFontMetrics();
                String up = text.toUpperCase(Locale.ROOT);
                int shift = b.getClientProperty("badge") instanceof Integer n && n > 0 ? -badgeRoom(b, n) / 2 : k.equals("start") ? 9 : 0;
                int x = r.x + (r.width - fm.stringWidth(up)) / 2 + shift;
                if (b.getIcon() != null) x = iconStart(b, fm.stringWidth(up)) + b.getIcon().getIconWidth() + b.getIconTextGap();
                int y = (b.getHeight() - 2 + fm.getAscent() - fm.getDescent()) / 2;
                g2.drawString(up, x, y);
                return;
            }
            Color fg = !b.isEnabled() ? DIM : switch (k) {
                case "primary" -> ACCENT_INK;
                case "start" -> START_INK;
                case "nav" -> on ? STRONG : SOFT;
                case "danger" -> FAULT_TEXT;
                case "link" -> b.getModel().isRollover() ? TEXT : MUTED;
                default -> TEXT;
            };
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(fg);
            if (k.equals("nav") && on) g2.setFont(bold(13f));
            FontMetrics fm = g2.getFontMetrics();
            int shift = b.getClientProperty("badge") instanceof Integer n && n > 0 ? -badgeRoom(b, n) / 2 : 0;
            BasicGraphicsUtils.drawStringUnderlineCharAt(b, g2, text, -1, r.x + shift, r.y + fm.getAscent());
        }

        @Override protected void paintFocus(Graphics g, AbstractButton b, Rectangle v, Rectangle t, Rectangle i) { }

        /** Swing lays out an icon beside the plain text; on the rack the capitals are wider, so icon and text are centred again. */
        @Override protected void paintIcon(Graphics g, JComponent c, Rectangle iconRect) {
            AbstractButton b = (AbstractButton) c;
            if (rack() && b.getText() != null && !b.getText().isEmpty() && !kind(b).equals("plain")) {
                int textW = c.getFontMetrics(engraved(b.getFont())).stringWidth(b.getText().toUpperCase(Locale.ROOT));
                b.getIcon().paintIcon(c, g, iconStart(b, textW), iconRect.y);
                return;
            }
            super.paintIcon(g, c, iconRect);
        }

        private static int iconStart(AbstractButton b, int textW) {
            return (b.getWidth() - (b.getIcon().getIconWidth() + b.getIconTextGap() + textW)) / 2;
        }
    }

    /** A drop-down like the buttons: a grey rounded field with a chevron, no focus line inside. */
    public static final class FlatComboUI extends javax.swing.plaf.basic.BasicComboBoxUI {
        public static ComponentUI createUI(JComponent c) { return new FlatComboUI(); }

        @Override protected void installDefaults() {
            super.installDefaults();
            comboBox.setOpaque(false);
            comboBox.setBorder(new EmptyBorder(0, 14, 0, 8));
            comboBox.setBackground(CONTROL);
            comboBox.setForeground(TEXT);
            comboBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            comboBox.addMouseListener(hover);
        }

        @Override protected void uninstallDefaults() { comboBox.removeMouseListener(hover); super.uninstallDefaults(); }

        /** Under the pointer it lights as a key does; the arrow is a child, so it reports too. */
        private boolean over;
        private final java.awt.event.MouseAdapter hover = new java.awt.event.MouseAdapter() {
            @Override public void mouseEntered(java.awt.event.MouseEvent e) { over = true; comboBox.repaint(); }
            @Override public void mouseExited(java.awt.event.MouseEvent e) {
                over = comboBox.isShowing() && comboBox.getMousePosition(true) != null; // into the arrow is still over
                comboBox.repaint();
            }
        };

        @Override protected JButton createArrowButton() {
            JButton b = new JButton() {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(isEnabled() ? MUTED : DIM);
                    g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int cx = getWidth() / 2, cy = getHeight() / 2;
                    g2.drawPolyline(new int[] { cx - 4, cx, cx + 4 }, new int[] { cy - 2, cy + 2, cy - 2 }, 3);
                    g2.dispose();
                }
            };
            b.putClientProperty("kind", "plain");
            b.setOpaque(false);
            b.setContentAreaFilled(false);
            b.setBorderPainted(false);
            b.setFocusable(false);
            b.setBorder(new EmptyBorder(0, 0, 0, 0));
            b.setPreferredSize(new Dimension(28, 28));
            b.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Open the list"));
            b.addMouseListener(hover);
            return b;
        }

        @Override public void paint(Graphics g, JComponent c) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(!c.isEnabled() ? FRAME : comboBox.isPopupVisible() || over ? CONTROL_HOVER : CONTROL);
            int arc = c.getHeight();
            g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), arc, arc);
            if (comboBox.hasFocus()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(0, 0, c.getWidth() - 1, c.getHeight() - 1, arc, arc);
            }
            g2.dispose();
            super.paint(g, c);
        }

        @Override public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean hasFocus) { }

        @Override public void paintCurrentValue(Graphics g, Rectangle bounds, boolean hasFocus) {
            Object v = comboBox.getSelectedItem();
            if (v == null) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(comboBox.getFont());
            g2.setColor(comboBox.isEnabled() ? TEXT : DIM);
            FontMetrics fm = g2.getFontMetrics();
            int x = bounds.x, y = bounds.y + (bounds.height + fm.getAscent() - fm.getDescent()) / 2;
            g2.drawString(fit(v.toString(), fm, bounds.width + 12), x, y); // the arrow sits in the middle of its square: 12 px before it stay free
            g2.dispose();
        }

        /** The text, ending in "…" when it is wider than the room, so a narrow list never runs under its arrow. */
        private static String fit(String text, FontMetrics fm, int room) {
            if (fm.stringWidth(text) <= room) return text;
            int end = text.length();
            while (end > 1 && fm.stringWidth(text.substring(0, end).stripTrailing() + "…") > room) end--;
            return text.substring(0, end).stripTrailing() + "…";
        }

        /** The open list shows its values in the middle of each line. */
        @Override protected ListCellRenderer<Object> createRenderer() {
            javax.swing.plaf.basic.BasicComboBoxRenderer.UIResource r = new javax.swing.plaf.basic.BasicComboBoxRenderer.UIResource();
            r.setHorizontalAlignment(SwingConstants.CENTER);
            return r;
        }

        @Override protected javax.swing.plaf.basic.ComboPopup createPopup() {
            javax.swing.plaf.basic.BasicComboPopup p = new javax.swing.plaf.basic.BasicComboPopup(comboBox);
            p.setBorder(BorderFactory.createLineBorder(LINE));
            p.getList().setBackground(FRAME);
            p.getList().setForeground(TEXT);
            p.getList().setSelectionBackground(ACCENT_SEL);
            p.getList().setSelectionForeground(STRONG);
            p.getList().setFont(comboBox.getFont());
            // the list's selection follows the pointer; off the list it goes back to the chosen value, so no line stays lit
            p.getList().addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseExited(java.awt.event.MouseEvent e) { p.getList().setSelectedIndex(comboBox.getSelectedIndex()); }
            });
            return p;
        }
    }

    public static final class ThinScrollBarUI extends BasicScrollBarUI {
        public static ComponentUI createUI(JComponent c) { return new ThinScrollBarUI(); }

        @Override protected void configureScrollBarColors() {
            thumbColor = CONTROL_HOVER;
            trackColor = WELL;
        }
        @Override protected JButton createDecreaseButton(int o) { return zero(); }
        @Override protected JButton createIncreaseButton(int o) { return zero(); }
        private static JButton zero() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }
        @Override public Dimension getPreferredSize(JComponent c) {
            return scrollbar.getOrientation() == JScrollBar.VERTICAL ? new Dimension(10, 48) : new Dimension(48, 10);
        }
        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(trackColor);
            g.fillRect(r.x, r.y, r.width, r.height);
        }
        @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty()) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // in light the hover grey would vanish on the pale track
            g2.setColor(light ? (isThumbRollover() ? MUTED : LINE) : isThumbRollover() ? LINE : thumbColor);
            g2.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, 6, 6);
            g2.dispose();
        }
    }

    /** A rounded check box like Patchbay's: filled accent with a dark tick when on. */
    static final class CheckIcon implements Icon {
        @Override public int getIconWidth() { return 18; }
        @Override public int getIconHeight() { return 18; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            boolean on = c instanceof AbstractButton b && b.getModel().isSelected();
            boolean enabled = c.isEnabled();
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (on) {
                g2.setColor(enabled ? ACCENT : DIM);
                g2.fillRoundRect(x, y, 18, 18, 6, 6);
                g2.setColor(ACCENT_INK);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[] { x + 4, x + 8, x + 14 }, new int[] { y + 9, y + 13, y + 5 }, 3);
            } else {
                g2.setColor(enabled ? (light ? MUTED : DIM) : HAIR); // light's DIM barely shows on the table
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(x + 1, y + 1, 16, 16, 5, 5);
            }
            g2.dispose();
        }
    }

    /** A line around a component with rounded corners. */
    /** Text fields fill only inside their round border (Round), so no square corners show around them. */
    public static final class FieldUI extends javax.swing.plaf.basic.BasicTextFieldUI {
        public static javax.swing.plaf.ComponentUI createUI(JComponent c) { return new FieldUI(); }
        @Override public void installUI(JComponent c) { super.installUI(c); c.setOpaque(false); }
        @Override public void update(Graphics g, JComponent c) { fillRound(g, c); paint(g, c); }
    }

    /** FieldUI for password fields. */
    public static final class SecretUI extends javax.swing.plaf.basic.BasicPasswordFieldUI {
        public static javax.swing.plaf.ComponentUI createUI(JComponent c) { return new SecretUI(); }
        @Override public void installUI(JComponent c) { super.installUI(c); c.setOpaque(false); }
        @Override public void update(Graphics g, JComponent c) { fillRound(g, c); paint(g, c); }
    }

    private static void fillRound(Graphics g, JComponent c) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(c.getBackground());
        int arc = Math.min(c.getHeight(), 28);
        g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), arc, arc);
        g2.dispose();
    }

    static final class Round extends AbstractBorder {
        private final int radius;
        private final Color color;
        private final Insets pad;
        Round(int radius, Color color, Insets pad) { this.radius = radius; this.color = color; this.pad = pad; }
        @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(c.isFocusOwner() ? ACCENT : color);
            g2.drawRoundRect(x, y, w - 1, h - 1, Math.min(h, 28), Math.min(h, 28));
            g2.dispose();
        }
        @Override public Insets getBorderInsets(Component c) { return new Insets(pad.top, pad.left, pad.bottom, pad.right); }
    }

    /** A column for a scroll pane that takes the pane's width, so rows with right-hand parts never run off the edge. */
    static final class Column extends JPanel implements Scrollable {
        Column() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return r.height; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** A panel with a rounded fill and a hairline, for cards. */
    static class Card extends Fade {
        private final Color fill;
        private Object fadedFor;
        Card(LayoutManager layout, Color fill) {
            super(layout);
            this.fill = fill;
            setOpaque(false);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(fill);
            int arc = 28; // radius 14
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            g2.dispose();
        }
        /** Fades the content in when it is about something else than last time (a details card's selection), not on a refresh. */
        void fadeInFor(Object what) {
            if (fadedFor != null && !fadedFor.equals(what)) fadeIn();
            fadedFor = what;
        }
    }

    /** An on/off switch (a real toggle button: Tab reaches it, Space flips it); the consumer gets the new state. */
    static final class Switch extends JToggleButton {
        Switch(boolean on, String label, Consumer<Boolean> changed) {
            super("", on);
            putClientProperty("kind", "switch");
            setPreferredSize(new Dimension(40, 24));
            setMinimumSize(new Dimension(40, 24));
            setMaximumSize(new Dimension(40, 24));
            setToolTipText(label);
            getAccessibleContext().setAccessibleName(label);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(0, 0, 0, 0));
            // only our own drawing: the system look (Aqua on macOS) would paint a white button behind it
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            knob = on ? 1 : 0;
            addItemListener(e -> { // the knob slides over
                double from = knob, to = isSelected() ? 1 : 0;
                slide = animate(slide, 140, p -> { knob = from + (to - from) * p; repaint(); });
            });
            addActionListener(e -> changed.accept(isSelected()));
        }
        private double knob;
        private javax.swing.Timer slide;
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int x = (getWidth() - 36) / 2, y = (getHeight() - 20) / 2;
            paintSwitch(g2, x, y, knob, isEnabled());
            if (isFocusOwner()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(x - 2, y - 2, 39, 23, 24, 24);
            }
            g2.dispose();
        }
    }

    /** The 36 by 20 on/off switch, as Switch draws it; list rows paint it too. */
    static void paintSwitch(Graphics2D g2, int x, int y, boolean on, boolean enabled) { paintSwitch(g2, x, y, on ? 1 : 0, enabled); }

    /** The switch part way: on from 0 (off) to 1 (on), as its knob slides. */
    static void paintSwitch(Graphics2D g2, int x, int y, double on, boolean enabled) {
        g2.setColor(!enabled ? DISABLED : blend(LINE, ACCENT, on));
        g2.fillRoundRect(x, y, 36, 20, 20, 20);
        g2.setColor(!enabled ? DIM : blend(MUTED, ACCENT_INK, on));
        g2.fillOval(x + 2 + (int) Math.round(16 * on), y + 2, 16, 16);
    }

    /** Cmd+F (Ctrl+F elsewhere) anywhere in the section puts the cursor in its search field. */
    static void focusSearch(JComponent section, JTextField field) {
        int menu = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        section.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F, menu), "focusSearch");
        section.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F, menu), "focusSearch");
        section.getActionMap().put("focusSearch", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                if (!section.isShowing()) return;
                field.requestFocusInWindow();
                field.selectAll();
            }
        });
    }

    /**
     * A release's "What's new" (its description on GitHub, see SelfUpdate.whatsNewHtml) as text in the page, without
     * a scroll bar of its own; null when the release says nothing.
     */
    static JComponent releaseNotes(String markdown) {
        String html = SelfUpdate.whatsNewHtml(markdown);
        if (html == null || html.isBlank()) return null;
        JEditorPane text = new JEditorPane();
        // the caret stays put: set at the end of the text, it would scroll the page under it down to the notes
        ((javax.swing.text.DefaultCaret) text.getCaret()).setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        text.setContentType("text/html");
        text.setText("<html><body style='font-family:" + text(13f).getFamily() + "; font-size:13pt; color:"
            + hex(SOFT) + ";'>" + html + "</body></html>");
        text.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        text.setFont(text(13f));
        text.setEditable(false);
        text.setOpaque(false);
        text.setBorder(null);
        text.setAlignmentX(Component.LEFT_ALIGNMENT);
        return text;
    }

    /** A 20 by 20 icon of one of paintMark's marks, for the side panel's smart lists. */
    static Icon glyph(String kind, Color colour) {
        return new Icon() {
            @Override public int getIconWidth() { return 20; }
            @Override public int getIconHeight() { return 20; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (kind.equals("problem")) { // a ring with an exclamation mark
                    g2.setColor(colour);
                    g2.setStroke(new BasicStroke(1.6f));
                    g2.drawOval(x + 3, y + 3, 14, 14);
                    g2.fillRoundRect(x + 9, y + 6, 2, 6, 2, 2);
                    g2.fillOval(x + 9, y + 13, 2, 2);
                } else paintMark(g2, kind, x + 5, y + 10, colour);
                g2.dispose();
            }
        };
    }

    /**
     * Dark or light, as a sun and a moon in one track: the round knob sits on the one in use
     * (sun on the left for light, moon on the right for dark). Clicking anywhere switches.
     */
    static final class ModeSwitch extends JToggleButton {
        private final String lightName, darkName;

        ModeSwitch(boolean light, String lightName, String darkName, Consumer<Boolean> changed) {
            super("", light);
            this.lightName = lightName;
            this.darkName = darkName;
            putClientProperty("kind", "switch");
            setPreferredSize(new Dimension(60, 28));
            setMinimumSize(new Dimension(60, 28));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(0, 0, 0, 0));
            // only our own drawing: the system look (Aqua on macOS) would paint a white button behind it
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            describe();
            addActionListener(e -> { describe(); repaint(); changed.accept(isSelected()); });
        }

        private void describe() {
            String now = isSelected() ? lightName : darkName;
            setToolTipText(now);
            getAccessibleContext().setAccessibleName(now);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            boolean light = isSelected();
            int w = 56, h = 26, x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
            g2.setColor(getModel().isRollover() ? CONTROL_HOVER : CONTROL);
            g2.fillRoundRect(x, y, w, h, h, h);
            g2.setColor(EDGE);
            g2.drawRoundRect(x, y, w - 1, h - 1, h, h);
            int d = h - 6;
            int sunX = x + 3, moonX = x + w - 3 - d, ky = y + 3;
            int kx = light ? sunX : moonX;
            g2.setColor(ACCENT);
            g2.fillOval(kx, ky, d, d);
            float scx = sunX + d / 2f, mcx = moonX + d / 2f, cy = ky + d / 2f;
            sun(g2, scx, cy, light ? Color.WHITE : DIM);
            moon(g2, mcx, cy, light ? DIM : Color.WHITE);
            if (isFocusOwner()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(x - 2, y - 2, w + 3, h + 3, h + 4, h + 4);
            }
            g2.dispose();
        }

        private static void sun(Graphics2D g2, float cx, float cy, Color c) {
            g2.setColor(c);
            g2.fill(new java.awt.geom.Ellipse2D.Float(cx - 3.2f, cy - 3.2f, 6.4f, 6.4f));
            g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < 8; i++) {
                double a = Math.PI / 4 * i;
                float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
                g2.draw(new java.awt.geom.Line2D.Float(cx + c1 * 5.4f, cy + s1 * 5.4f, cx + c1 * 7.2f, cy + s1 * 7.2f));
            }
        }

        private static void moon(Graphics2D g2, float cx, float cy, Color c) {
            java.awt.geom.Area moon = new java.awt.geom.Area(new java.awt.geom.Ellipse2D.Float(cx - 5.5f, cy - 5.5f, 11f, 11f));
            moon.subtract(new java.awt.geom.Area(new java.awt.geom.Ellipse2D.Float(cx - 2.2f, cy - 7.6f, 11f, 11f)));
            g2.setColor(c);
            g2.fill(moon);
        }
    }

    /**
     * "Update available" across a section, as macOS shows it: the text and what is new on the left,
     * a red count and a chevron on the right. Hidden while there is nothing to update; clicking it runs onClick.
     */
    static final class UpdateBar extends JButton {
        private int count;
        private String detail = "";
        /** The words before the detail; the update title unless a section sets its own (Problems). */
        java.util.function.IntFunction<String> head = UpdateBar::title;

        UpdateBar(Runnable onClick) {
            putClientProperty("kind", "plain");
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addActionListener(e -> onClick.run());
            setVisible(false);
        }

        static String title(int count) {
            return count == 1 ? PatchbayLauncher.t("Update available")
                : PatchbayLauncher.t("Updates available");
        }

        void show(int count, String detail) {
            this.count = count;
            this.detail = detail == null ? "" : detail;
            getAccessibleContext().setAccessibleName(head.apply(count) + ": " + count + (this.detail.isEmpty() ? "" : ". " + this.detail));
            setToolTipText(this.detail.isEmpty() ? null : this.detail);
            setVisible(count > 0);
            repaint();
        }

        @Override public Dimension getPreferredSize() { return new Dimension(200, 40); }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, 40); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            g2.setColor(getModel().isRollover() ? CONTROL : FRAME);
            int arc = 28;
            g2.fillRoundRect(0, 0, w, h, arc, arc);
            if (isFocusOwner()) {
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
            }
            // right: count and chevron
            String n = String.valueOf(count);
            g2.setFont(bold(12f));
            FontMetrics bm = g2.getFontMetrics();
            int bw = Math.max(20, bm.stringWidth(n) + 12), bx = w - 14 - 8 - 10 - bw, by = (h - 20) / 2;
            g2.setColor(BADGE);
            g2.fillRoundRect(bx, by, bw, 20, 20, 20);
            g2.setColor(Color.WHITE);
            g2.drawString(n, bx + (bw - bm.stringWidth(n)) / 2, by + (20 + bm.getAscent() - bm.getDescent()) / 2);
            g2.setColor(MUTED);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int cx = w - 14 - 6, cy = h / 2;
            g2.drawPolyline(new int[] { cx, cx + 5, cx }, new int[] { cy - 5, cy, cy + 5 }, 3);
            // left: title and what is new, cut to fit
            g2.setFont(text(13f));
            FontMetrics fm = g2.getFontMetrics();
            String head = this.head.apply(count);
            int x = 14, base = (h + fm.getAscent() - fm.getDescent()) / 2, room = bx - 12 - x;
            g2.setColor(TEXT);
            g2.drawString(head, x, base);
            int used = fm.stringWidth(head);
            if (!detail.isEmpty() && room - used > 40) {
                String more = " · " + detail;
                while (more.length() > 4 && fm.stringWidth(more) > room - used) more = more.substring(0, more.length() - 2) + "…";
                if (more.endsWith("……")) more = more.substring(0, more.length() - 1);
                g2.setColor(MUTED);
                g2.drawString(more, x + used, base);
            }
            g2.dispose();
        }
    }

    // ---------- labels and layout ----------

    static JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font);
        l.setForeground(color);
        return l;
    }

    /** Text that wraps to the width it is given; width is what it asks for when nothing gives it more. */
    static JLabel wrapped(String text, int width, Color color, float size) {
        String safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        JLabel l = new Wrap("<html>" + safe + "</html>", width);
        l.setFont(text(size));
        l.setForeground(color);
        return l;
    }

    /**
     * An HTML label that wraps at its current width, so text in a panel the user can widen fills it.
     * It asks for the given width; a layout that gives it more (a column, the centre of a border layout) gets taller-to-shorter text.
     */
    static final class Wrap extends JLabel {
        private final int hint;
        private int measured = -1;

        Wrap(String html, int hint) {
            super(html);
            this.hint = hint;
            setVerticalAlignment(SwingConstants.TOP);
            addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override public void componentResized(java.awt.event.ComponentEvent e) {
                    if (getWidth() != measured) { measured = getWidth(); revalidate(); }
                }
            });
        }

        private int heightAt(int width) {
            Object v = getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey);
            Insets in = getInsets();
            if (!(v instanceof javax.swing.text.View view)) return super.getPreferredSize().height;
            int w = Math.max(20, width - in.left - in.right);
            view.setSize(w, 0);
            return (int) Math.ceil(view.getPreferredSpan(javax.swing.text.View.Y_AXIS)) + in.top + in.bottom;
        }

        @Override public Dimension getPreferredSize() {
            if (isPreferredSizeSet()) return super.getPreferredSize();
            return new Dimension(hint, heightAt(getWidth() > 0 ? getWidth() : hint));
        }
        @Override public Dimension getMinimumSize() { return new Dimension(Math.min(hint, 60), getPreferredSize().height); }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
    }

    /** A picture that takes the width it is given (up to its own) and keeps its proportions; at most maxHeight tall. */
    static final class Picture extends JComponent {
        private java.awt.image.BufferedImage image;
        private final int hint, maxHeight;
        private int measured = -1;

        Picture(int hint, int maxHeight) {
            this.hint = hint;
            this.maxHeight = maxHeight;
            addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override public void componentResized(java.awt.event.ComponentEvent e) {
                    if (getWidth() != measured) { measured = getWidth(); revalidate(); repaint(); }
                }
            });
        }

        void setImage(java.awt.image.BufferedImage img) { image = img; revalidate(); repaint(); }

        @Override public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {
                @Override public javax.accessibility.AccessibleRole getAccessibleRole() { return javax.accessibility.AccessibleRole.ICON; }
            };
            return accessibleContext;
        }

        private Dimension fit(int width) {
            if (image == null) return new Dimension(0, 0);
            double scale = Math.min(1.0, Math.min((double) width / image.getWidth(), (double) maxHeight / image.getHeight()));
            return new Dimension(Math.max(1, (int) (image.getWidth() * scale)), Math.max(1, (int) (image.getHeight() * scale)));
        }

        @Override public Dimension getPreferredSize() {
            if (image == null) return new Dimension(0, 0);
            return new Dimension(Math.min(hint, image.getWidth()), fit(getWidth() > 0 ? getWidth() : hint).height);
        }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        @Override protected void paintComponent(Graphics g) {
            if (image == null) return;
            Dimension d = fit(getWidth());
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.drawImage(image, 0, 0, d.width, d.height, null);
            g2.dispose();
        }
    }

    /** A copy no wider than maxWidth, scaled once with care, for pictures shown many times. */
    static java.awt.image.BufferedImage shrink(java.awt.image.BufferedImage img, int maxWidth) {
        if (img.getWidth() <= maxWidth) return img;
        int w = maxWidth, h = Math.max(1, (int) Math.round(img.getHeight() * (double) maxWidth / img.getWidth()));
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(img.getScaledInstance(w, h, Image.SCALE_SMOOTH), 0, 0, null);
        g.dispose();
        return out;
    }

    // ---------- the list and its details, side by side ----------

    /** The details' share of the width, the same in every section; dragging the divider changes it, a double-click resets it. */
    static final double DETAILS_SHARE = 0.36;
    private static final java.util.List<JSplitPane> SPLITS = new java.util.ArrayList<>();

    static double detailsShare() {
        try {
            double v = Double.parseDouble(String.valueOf(I18n.setting("detailsShare")));
            return Math.max(0.2, Math.min(0.5, v));
        } catch (RuntimeException none) {
            return DETAILS_SHARE;
        }
    }

    /** A list on the left and its details on the right with a divider between them that the user can drag. */
    static JSplitPane split(JComponent list, JComponent details) {
        JSplitPane sp = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, true, list, details);
        sp.setUI(new SplitUI());
        sp.setBorder(null);
        sp.setOpaque(false);
        sp.setDividerSize(16);
        list.setMinimumSize(new Dimension(420, 100));
        details.setMinimumSize(new Dimension(280, 100));
        sp.setResizeWeight(1 - detailsShare());
        sp.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Divider between the list and the details"));
        SPLITS.add(sp);
        sp.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { place(sp, detailsShare()); }
        });
        return sp;
    }

    /** Puts the divider where the details get this share of the width, keeping both sides above their minimum. */
    private static void place(JSplitPane sp, double share) {
        int room = sp.getWidth() - sp.getDividerSize();
        if (room <= 0) return;
        int details = (int) Math.round(room * share);
        details = Math.max(sp.getRightComponent().getMinimumSize().width, Math.min(details, room - sp.getLeftComponent().getMinimumSize().width));
        sp.setResizeWeight(1 - share);
        sp.setDividerLocation(room - details);
    }

    private static void remember(double share) {
        I18n.remember("detailsShare", String.format(Locale.ROOT, "%.3f", share));
        for (JSplitPane other : SPLITS) place(other, share);
    }

    /** The divider: a short bar in the middle that turns orange under the pointer; dragging it or double-clicking resets. */
    static final class SplitUI extends javax.swing.plaf.basic.BasicSplitPaneUI {
        @Override public javax.swing.plaf.basic.BasicSplitPaneDivider createDefaultDivider() {
            javax.swing.plaf.basic.BasicSplitPaneDivider d = new javax.swing.plaf.basic.BasicSplitPaneDivider(this) {
                private boolean over;
                {
                    setBorder(null);
                    setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
                    addMouseListener(new java.awt.event.MouseAdapter() {
                        @Override public void mouseEntered(java.awt.event.MouseEvent e) { over = true; repaint(); }
                        @Override public void mouseExited(java.awt.event.MouseEvent e) { over = false; repaint(); }
                        @Override public void mouseReleased(java.awt.event.MouseEvent e) {
                            JSplitPane sp = splitPane;
                            int room = sp.getWidth() - sp.getDividerSize();
                            if (room > 0) remember((double) (room - sp.getDividerLocation()) / room);
                        }
                        @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                            if (e.getClickCount() == 2) remember(DETAILS_SHARE);
                        }
                    });
                }
                @Override public void paint(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(over ? ACCENT : DIM);
                    int w = 4, h = 44;
                    g2.fillRoundRect((getWidth() - w) / 2, (getHeight() - h) / 2, w, h, 4, 4);
                    g2.dispose();
                }
            };
            return d;
        }
        @Override public void installUI(JComponent c) {
            super.installUI(c);
            c.setBorder(null);
        }
    }

    /** "Track: Hibernate Tracks" as a grey prefix and a light name. */
    static String twoTone(String name) {
        int colon = name.indexOf(':');
        String safe = name.replace("&", "&amp;").replace("<", "&lt;");
        if (colon < 0 || colon > 30) return "<html><nobr>" + safe + "</nobr></html>";
        return "<html><nobr><font color='" + hex(MUTED) + "'>" + safe.substring(0, colon + 1) + "</font>" + safe.substring(colon + 1) + "</nobr></html>";
    }

    // Category colours after Bitwig's track colours; the light set is darker so it reads on the pale background.
    private static final Color[] CATEGORY_DARK = { new Color(0xFF5A6E), new Color(0xFF8F3A), new Color(0xF2D34A), new Color(0xBBDD21), new Color(0x4FC42A),
        new Color(0x26D098), new Color(0x1FD0E0), new Color(0x5CA8EE), new Color(0xC36EFF), new Color(0xFF6EC0) };
    private static final Color[] CATEGORY_LIGHT = { new Color(0xC2283E), new Color(0xC45F0A), new Color(0x9A7B00), new Color(0x6E8A00), new Color(0x2F8A12),
        new Color(0x12876A), new Color(0x0A8592), new Color(0x2F6FB8), new Color(0x8A3FC7), new Color(0xC23A86) };

    /** A colour for each category of a list: the categories in alphabetical order take the palette in turn, so neighbours never share one. */
    /** A colour from the category palette, by position: neighbours never share one. */
    static Color categoryColour(int i) {
        Color[] palette = light ? CATEGORY_LIGHT : CATEGORY_DARK;
        return palette[Math.floorMod(i, palette.length)];
    }

    static final class TypeColours {
        private final java.util.Map<String, Integer> order = new java.util.HashMap<>();

        void reset(java.util.stream.Stream<String> categories) {
            order.clear();
            categories.filter(c -> !c.isEmpty()).map(c -> c.toLowerCase(Locale.ROOT)).distinct().sorted().forEach(c -> order.put(c, order.size()));
        }

        Color colour(String category) {
            Integer i = order.get(category.toLowerCase(Locale.ROOT));
            return i == null ? MUTED : categoryColour(i);
        }
    }

    /** A row of tabs in a rounded well, like the sections in the top bar; the tabs are buttons of kind "nav". */
    static JPanel tabStrip(String name) {
        JPanel tabs = new TabStrip();
        tabs.setOpaque(false);
        tabs.setBorder(new EmptyBorder(3, 3, 3, 3));
        tabs.getAccessibleContext().setAccessibleName(name);
        return tabs;
    }

    /** The well of tabStrip; the chosen tab's pill slides over to a newly chosen tab. */
    private static final class TabStrip extends JPanel {
        private Component chosen; // the tab the pill belongs to
        private Rectangle pill; // where the pill is while it slides
        private javax.swing.Timer slide;

        TabStrip() {
            super(new FlowLayout(FlowLayout.CENTER, rack() ? 6 : 2, 0));
            // a tab turns current (the callers set the "current" property): the pill slides over from the last one
            addContainerListener(new java.awt.event.ContainerAdapter() {
                @Override public void componentAdded(java.awt.event.ContainerEvent e) {
                    if (e.getChild() instanceof JComponent tab) tab.addPropertyChangeListener("current", ev -> {
                        if (Boolean.TRUE.equals(ev.getNewValue())) chose(tab);
                        else SwingUtilities.invokeLater(() -> { if (current() == null) chosen = null; }); // none: the next one shows at once
                    });
                }
            });
        }

        private boolean sliding() { return slide != null && slide.isRunning() && pill != null; }

        private Component current() {
            for (Component c : getComponents())
                if (c.isVisible() && c instanceof JComponent j && Boolean.TRUE.equals(j.getClientProperty("current"))) return c;
            return null;
        }

        private void chose(Component to) {
            if (to == chosen) return;
            Rectangle from = sliding() ? pill : chosen != null && chosen.getParent() == this && chosen.isVisible() ? chosen.getBounds() : null;
            chosen = to;
            if (slide != null) slide.stop();
            if (from == null || !isShowing()) { repaint(); return; }
            slide = animate(slide, 180, p -> {
                Rectangle b = to.getBounds();
                pill = new Rectangle((int) Math.round(from.x + (b.x - from.x) * p), b.y, (int) Math.round(from.width + (b.width - from.width) * p), b.height);
                repaint();
            });
        }

        @Override protected void paintComponent(Graphics gr) {
            if (rack()) return; // on the rack the tabs are a row of keys
            Graphics2D g2 = (Graphics2D) gr.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(WELL);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
            Component now = current();
            Rectangle r = now == null ? null : sliding() ? pill : now.getBounds(); // still: under the current tab, wherever the layout put it
            if (r != null) {
                g2.setColor(NAV_ON);
                g2.fillRoundRect(r.x, r.y, r.width, r.height, r.height, r.height);
            }
            g2.dispose();
        }
    }

    /**
     * A row of tools over a list: like row, but when the list is narrow the search field gives
     * up width down to 60 px and the parts after the first up to 10 px each. The list beside it is never narrower than this row at its smallest (see split).
     * Call it once the parts have their sizes.
     */
    static JPanel toolbar(int gap, JComponent... parts) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.X_AXIS));
        p.setOpaque(false);
        for (int i = 0; i < parts.length; i++) {
            JComponent c = parts[i];
            c.setAlignmentY(Component.CENTER_ALIGNMENT);
            Dimension pref = c.getPreferredSize();
            c.setMaximumSize(pref);
            int least = c instanceof JTextField ? 60 : i == 0 ? pref.width : pref.width - 10; // search down to 60, the lists a little
            c.setMinimumSize(new Dimension(Math.min(pref.width, least), pref.height));
            if (i > 0) { // the gap before a part goes with it when it hides (Browse's sort box, My gear's Add keys)
                Component strut = Box.createHorizontalStrut(gap);
                strut.setVisible(c.isVisible());
                c.addComponentListener(new java.awt.event.ComponentAdapter() {
                    @Override public void componentShown(java.awt.event.ComponentEvent e) { strut.setVisible(true); }
                    @Override public void componentHidden(java.awt.event.ComponentEvent e) { strut.setVisible(false); }
                });
                p.add(strut);
            }
            p.add(c);
        }
        p.add(Box.createHorizontalGlue());
        return p;
    }

    static JPanel row(int gap, Component... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) p.add(Box.createHorizontalStrut(gap));
            p.add(parts[i]);
        }
        return p;
    }

    /**
     * A section page: a title and a line under it, actions on the right, the body, and a footer
     * with a status line on the left and actions on the right. Any part may be null.
     */
    /**
     * A section with a list, the same on every such tab: an optional strip, the list beside its details (see split
     * with tools), and the foot. No title and no counts line: the tab strip names the section and the side panel
     * counts (title and stats are kept for the callers; stats may be null).
     */
    static JPanel listPage(String title, JLabel stats, JComponent strip, JComponent body, JComponent footLeft, JComponent footRight) {
        JPanel all = new JPanel(new BorderLayout(0, 10));
        all.setOpaque(false);
        if (strip != null) all.add(strip, BorderLayout.NORTH);
        all.add(body, BorderLayout.CENTER);
        JPanel p = page(title, null, null, all, footLeft, footRight);
        ((JComponent) ((BorderLayout) p.getLayout()).getLayoutComponent(BorderLayout.CENTER)).setBorder(
            new EmptyBorder(16, 18, footLeft == null && footRight == null ? 18 : 0, 18));
        return p;
    }

    /** A text field that says what it is for while it is empty ("Search"), in a quieter colour. */
    static final class HintField extends JTextField {
        private final String hint;

        HintField(String hint) {
            this.hint = hint;
            getAccessibleContext().setAccessibleName(hint);
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (!getText().isEmpty()) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(getFont());
            g2.setColor(DIM);
            Insets in = getInsets();
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(hint, in.left, in.top + (getHeight() - in.top - in.bottom + fm.getAscent() - fm.getDescent()) / 2);
            g2.dispose();
        }
    }

    /**
     * The list beside its details with a row of controls over each and a row under each, so the controls follow
     * the divider: over the list, tools at its left and atListEdge (Tick all) at its right edge; over the details,
     * atEdge (Refresh) at the window's edge. Under the list, listKeys at its left,
     * the status beside them and listActions ending at the list's right edge; under the details, detailsActions
     * ending at the window's edge.
     */
    static JSplitPane split(JComponent tools, JComponent atListEdge, JComponent list, JComponent besideRefresh, JComponent atEdge, JComponent details,
            JComponent status, JComponent listActions, JComponent detailsActions, JComponent listKeys) {
        int[] tall = { 0 };
        JPanel overList = new JPanel(new BorderLayout(8, 0)) { // the tools may wrap onto more lines in a narrow window
            @Override public Dimension getPreferredSize() { Dimension d = super.getPreferredSize(); return new Dimension(d.width, Math.max(d.height, tall[0])); }
        };
        overList.setOpaque(false);
        overList.add(tools, BorderLayout.CENTER); // takes what Tick all leaves; a toolbar's search field gives way
        overList.add(atListEdge, BorderLayout.EAST);
        JPanel left = new JPanel(new BorderLayout(0, 10)) {
            /** Never narrower than the tools over it at their smallest, with Tick all: the details give way instead. */
            @Override public Dimension getMinimumSize() {
                return new Dimension(Math.max(420, tools.getMinimumSize().width + 8 + atListEdge.getPreferredSize().width), 100);
            }
        };
        left.setOpaque(false);
        left.add(overList, BorderLayout.NORTH);
        left.add(list, BorderLayout.CENTER);
        JPanel overDetails = new JPanel(new BorderLayout(8, 0));
        overDetails.setOpaque(false);
        if (besideRefresh != null) overDetails.add(besideRefresh, BorderLayout.WEST);
        overDetails.add(atEdge, BorderLayout.EAST);
        // both rows are as tall as the taller one, so the list and the details start on one line
        tall[0] = Math.max(overList.getPreferredSize().height, overDetails.getPreferredSize().height);
        overDetails.setPreferredSize(new Dimension(overDetails.getPreferredSize().width, tall[0]));
        // the details are never narrower than the keys under them (their words change: counts, language), so none is cut off
        JPanel right = new JPanel(new BorderLayout(0, 10)) {
            @Override public Dimension getMinimumSize() {
                return new Dimension(Math.max(280, detailsActions == null ? 0 : detailsActions.getPreferredSize().width + 8), 100);
            }
        };
        right.setOpaque(false);
        right.add(overDetails, BorderLayout.NORTH);
        right.add(details, BorderLayout.CENTER);
        // the rows under the list and the details take no room while they have nothing to show (no status, no key, no meter)
        JPanel[] under = new JPanel[2];
        for (int i = 0; i < 2; i++) {
            int gap = i == 0 ? 12 : 0;
            under[i] = new JPanel(new BorderLayout(gap, 0)) {
                @Override public Dimension getPreferredSize() {
                    if (!live(under[0]) && !live(under[1])) return new Dimension(0, 0);
                    Dimension a = under[0].getLayout().preferredLayoutSize(under[0]), b = under[1].getLayout().preferredLayoutSize(under[1]);
                    return new Dimension(super.getPreferredSize().width, Math.max(a.height, b.height));
                }
            };
            under[i].setOpaque(false);
            under[i].setBorder(new EmptyBorder(10, 0, 0, 0));
        }
        if (status != null) under[0].add(status, BorderLayout.CENTER);
        if (listActions != null) under[0].add(listActions, BorderLayout.EAST);
        if (listKeys != null) under[0].add(listKeys, BorderLayout.WEST);
        if (detailsActions != null) under[1].add(detailsActions, BorderLayout.EAST);
        ((BorderLayout) left.getLayout()).setVgap(0);
        ((BorderLayout) right.getLayout()).setVgap(0);
        overList.setBorder(new EmptyBorder(0, 0, 10, 0));
        overDetails.setBorder(new EmptyBorder(0, 0, 10, 0));
        tall[0] += 10;
        overDetails.setPreferredSize(new Dimension(overDetails.getPreferredSize().width, tall[0]));
        left.add(under[0], BorderLayout.SOUTH);
        right.add(under[1], BorderLayout.SOUTH);
        return split(left, right);
    }

    /** True when a part has something to show: it is visible and, for a label, says something; for a panel, one of its parts does. */
    private static boolean live(Component c) {
        if (!c.isVisible()) return false;
        if (c instanceof JLabel l) return l.getIcon() != null || (l.getText() != null && !l.getText().isBlank());
        if (c instanceof Container box && !(c instanceof AbstractButton) && !(c instanceof JComboBox) && box.getComponentCount() > 0) {
            for (Component part : box.getComponents()) if (live(part)) return true;
            return false;
        }
        return !(c instanceof JPanel p) || p.getComponentCount() > 0;
    }

    /**
     * The progress meter in the row under a list, after ON and OFF: a line of small squares that light one by
     * one in amber, like a meter on a rack. Running (no count known) they fill and start again; with a count
     * they show how far it got and "3 / 8" beside them. Hidden while nothing runs.
     */
    static final class Leds extends JComponent {
        private static final int SQUARES = 16, SIDE = 9, GAP = 3;
        private int step, done, total;
        private final javax.swing.Timer sweep = new javax.swing.Timer(90, e -> { step = (step + 1) % (SQUARES + 4); repaint(); });

        Leds() {
            setOpaque(false);
            setFont(text(13f)); // as the keys beside it
            setVisible(false);
        }

        /** Running, with no count: the squares fill and start again. */
        void run() {
            total = 0;
            step = 0;
            sweep.start();
            light(true);
        }

        /** How far it got: done of total, with the count beside the squares. */
        void count(int done, int total) {
            sweep.stop();
            this.done = done;
            this.total = Math.max(1, total);
            light(true);
        }

        void stop() {
            sweep.stop();
            light(false);
        }

        private void light(boolean on) {
            if (isVisible() != on) { setVisible(on); revalidate(); }
            String text = label();
            setToolTipText(text == null ? PatchbayLauncher.t("Working…") : text);
            repaint();
        }

        private String label() { return total > 0 ? done + " / " + total : null; }

        @Override public Dimension getPreferredSize() {
            int w = SQUARES * (SIDE + GAP) - GAP;
            String text = label();
            if (text != null) w += 10 + getFontMetrics(engraved(getFont())).stringWidth(text);
            return new Dimension(w, rack() ? 34 : 32);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int lit = total > 0 ? Math.round(SQUARES * Math.min(1f, done / (float) total)) : Math.min(step, SQUARES);
            int y = (getHeight() - SIDE) / 2;
            for (int i = 0; i < SQUARES; i++) {
                int x = i * (SIDE + GAP);
                if (i < lit) {
                    g2.setColor(ACCENT);
                    g2.fillRoundRect(x, y, SIDE, SIDE, 3, 3);
                } else {
                    g2.setColor(rack() ? new Color(0x26282B) : CONTROL);
                    g2.fillRoundRect(x, y, SIDE, SIDE, 3, 3);
                    g2.setColor(rack() ? new Color(0x303236) : LINE);
                    g2.drawRoundRect(x, y, SIDE - 1, SIDE - 1, 3, 3);
                }
            }
            String text = label();
            if (text != null) {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                g2.setFont(engraved(getFont()));
                g2.setColor(SOFT);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, SQUARES * (SIDE + GAP) - GAP + 10, (getHeight() + fm.getAscent() - fm.getDescent()) / 2);
            }
            g2.dispose();
        }
    }

    /** The colour of "switched on": a green lamp. */
    static Color lampOn() { return light ? new Color(0x2E9E4F) : new Color(0x7ED957); }

    /**
     * ON and OFF under a list: two keys with a lamp that narrow the list to the switched-on or the switched-off
     * items. A pressed key's lamp is lit amber, otherwise dark. One pressed shows only those; both show every
     * installed one; none shows all. Kept under a settings key ("on", "off", "both" or empty).
     */
    static final class OnOff {
        private final String key;
        private final Runnable changed;
        private final JButton onKey = button("On", "secondary"), offKey = button("Off", "secondary");
        private boolean on, off;

        OnOff(String settingsKey, Runnable changed) {
            key = settingsKey;
            this.changed = changed;
            String saved = I18n.setting(key);
            on = "on".equals(saved) || "both".equals(saved);
            off = "off".equals(saved) || "both".equals(saved);
            onKey.setFocusable(false); // no ring after a click: the lamp alone shows the state
            offKey.setFocusable(false);
            onKey.addActionListener(e -> set(!on, off));
            offKey.addActionListener(e -> set(on, !off));
            show();
        }

        /** Sets both, keeps them and lists again. */
        void set(boolean on, boolean off) {
            this.on = on;
            this.off = off;
            I18n.remember(key, on && off ? "both" : on ? "on" : off ? "off" : "");
            show();
            changed.run();
        }

        /** Whether an item passes: everything with neither pressed, else only installed ones of a pressed kind. */
        boolean accepts(boolean installed, boolean switchedOn) {
            if (!on && !off) return true;
            return installed && (switchedOn ? on : off);
        }

        JComponent keys() { return row(8, onKey, offKey); }

        private void show() {
            Color dark = rack() ? new Color(0x2A2B2D) : DIM; // pressed: the lamp lit amber; not pressed: dark, no frame
            onKey.setIcon(new Lamp(on ? ACCENT : dark, on));
            offKey.setIcon(new Lamp(off ? ACCENT : dark, off));
            onKey.setToolTipText(PatchbayLauncher.t(on ? "Shows only the switched-on ones. Click to take this filter off." : "Show only the switched-on ones."));
            offKey.setToolTipText(PatchbayLauncher.t(off ? "Shows only the switched-off ones. Click to take this filter off." : "Show only the switched-off ones."));
            onKey.getAccessibleContext().setAccessibleDescription(onKey.getToolTipText());
            offKey.getAccessibleContext().setAccessibleDescription(offKey.getToolTipText());
            onKey.repaint();
            offKey.repaint();
        }
    }

    /** A lamp as an icon: a small round light, with a glow when lit. */
    private record Lamp(Color color, boolean lit) implements Icon {
        @Override public int getIconWidth() { return 12; }
        @Override public int getIconHeight() { return 12; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (lit) {
                g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 60));
                g2.fillOval(x, y, 12, 12);
            }
            g2.setColor(color);
            g2.fillOval(x + 2, y + 2, 8, 8);
            g2.dispose();
        }
    }

    /** A dialog's text, wrapped at a fixed width, so a long list of names doesn't stretch the window across the screen. */
    static JComponent message(String text) {
        JTextArea area = new JTextArea(text);
        area.setFont(text(13f));
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setEditable(false);
        area.setOpaque(false);
        area.setBorder(null);
        area.setSize(460, Short.MAX_VALUE);
        area.setPreferredSize(new Dimension(460, area.getPreferredSize().height));
        return area;
    }

    static JPanel page(String title, JComponent subtitle, JComponent actions, JComponent body, JComponent footLeft, JComponent footRight) {
        JPanel p = new JPanel(new BorderLayout(0, 0));
        p.setBackground(WELL);
        JPanel head = new JPanel(new BorderLayout(16, 0));
        head.setOpaque(false);
        head.setBorder(new EmptyBorder(16, 18, 12, 18));
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        // no big title: the tab strip already names the section
        if (subtitle != null) {
            if (subtitle instanceof JLabel l && l.getClientProperty("prose") == null) l.setFont(mono(12f));
            titles.add(subtitle);
        }
        head.add(titles, BorderLayout.CENTER);
        if (actions != null) {
            JPanel right = new JPanel(new BorderLayout());
            right.setOpaque(false);
            right.add(actions, BorderLayout.SOUTH);
            head.add(right, BorderLayout.EAST);
        }
        if (subtitle != null || actions != null) p.add(head, BorderLayout.NORTH);
        if (body != null) {
            JPanel wrap = new JPanel(new BorderLayout());
            wrap.setOpaque(false);
            wrap.setBorder(new EmptyBorder(subtitle != null || actions != null ? 0 : 16, 18, footLeft == null && footRight == null ? 18 : 0, 18));
            wrap.add(body, BorderLayout.CENTER);
            p.add(wrap, BorderLayout.CENTER);
        }
        if (footLeft != null || footRight != null) {
            JPanel foot = new JPanel(new BorderLayout(12, 0));
            foot.setOpaque(false);
            foot.setBorder(new EmptyBorder(12, 18, 14, 18));
            if (footLeft != null) foot.add(footLeft, BorderLayout.CENTER);
            if (footRight != null) foot.add(footRight, BorderLayout.EAST);
            p.add(foot, BorderLayout.SOUTH);
        }
        return p;
    }

    // ---------- tables ----------

    static void styleTable(JTable table) {
        hoverRows(table);
        table.setRowHeight(34);
        table.setShowVerticalLines(false);
        table.setShowHorizontalLines(true);
        table.setGridColor(HAIR);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setFillsViewportHeight(true);
        table.setBackground(WELL);
        table.setSelectionBackground(ACCENT_SEL);
        table.setSelectionForeground(TEXT);
        table.setFont(text(13f));
        JTableHeader h = table.getTableHeader();
        h.setReorderingAllowed(false);
        h.setPreferredSize(new Dimension(10, 28));
        h.setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, v == null ? "" : v.toString(), false, false, r, c);
                l.setBackground(FRAME);
                l.setForeground(MUTED);
                l.setFont(text(12f));
                l.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE), new EmptyBorder(0, 10, 0, 6)));
                return l;
            }
        });
        DefaultTableCellRenderer cells = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, v, s, false, r, c);
                l.setBorder(new EmptyBorder(0, 10, 0, 6));
                l.setFont(text(13f));
                l.setForeground(TEXT);
                return l;
            }
        };
        table.setDefaultRenderer(String.class, cells);
        table.setDefaultRenderer(Object.class, cells);
        TableCellRenderer checks = table.getDefaultRenderer(Boolean.class);
        table.setDefaultRenderer(Boolean.class, (t, v, s, f, r, c) -> {
            Component comp = checks.getTableCellRendererComponent(t, v, s, false, r, c);
            if (comp instanceof JCheckBox box) {
                // the selected row is marked with an accent edge on its left, as in the design
                box.setBorderPainted(s);
                box.setBorder(s ? BorderFactory.createMatteBorder(0, 2, 0, 0, ACCENT) : new EmptyBorder(0, 0, 0, 0));
                box.setHorizontalAlignment(SwingConstants.CENTER);
                box.setBackground(s ? ACCENT_SEL : WELL);
                box.setEnabled(t.isCellEditable(r, c) || Boolean.TRUE.equals(v));
            }
            return comp;
        });
        if (table.getDefaultEditor(Boolean.class) instanceof DefaultCellEditor e && e.getComponent() instanceof JCheckBox box) {
            box.setHorizontalAlignment(SwingConstants.CENTER);
            box.setBackground(ACCENT_SEL);
        }
    }

    /** Versions in the mono face. */
    static DefaultTableCellRenderer monoCells(Color color) {
        return new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, v, s, false, r, c);
                l.setBorder(new EmptyBorder(0, 10, 0, 6));
                l.setFont(mono(12f));
                l.setForeground(color);
                return l;
            }
        };
    }

    /** Names; a name starting with "~" is dimmed (a mod that can't run here). */
    static DefaultTableCellRenderer nameCells() {
        return new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                String name = v == null ? "" : v.toString();
                boolean dim = name.startsWith("~");
                if (dim) name = name.substring(1);
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, name, s, false, r, c);
                l.setToolTipText(name.isEmpty() ? null : name);
                l.setBorder(new EmptyBorder(0, 10, 0, 6));
                l.setFont(medium(13f));
                l.setForeground(dim ? MUTED : TEXT);
                return l;
            }
        };
    }

    /** The Type column of Mods and Devices: the same width in both, values in their category colours. */
    static void typeColumn(javax.swing.table.TableColumn column, java.util.function.Function<String, Color> colours) {
        column.setMinWidth(104);
        column.setMaxWidth(130);
        column.setCellRenderer(categoryCells(colours));
    }

    /** A Category column in its category colour; a value starting with "~" is dimmed (a mod that can't run here). */
    private static DefaultTableCellRenderer categoryCells(java.util.function.Function<String, Color> colours) {
        return new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                String category = v == null ? "" : v.toString();
                boolean dim = category.startsWith("~");
                if (dim) category = category.substring(1);
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, category, s, false, r, c);
                l.setToolTipText(category.isEmpty() ? null : category);
                l.setBorder(new EmptyBorder(0, 10, 0, 6));
                l.setFont(text(13f));
                l.setForeground(dim ? DIM : colours.apply(category));
                return l;
            }
        };
    }

    /** The favourite mark: a star, filled in the accent when on, an outline otherwise. Clicks are the table's to handle. */
    static TableCellRenderer starCells() {
        return new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                JLabel l = (JLabel) super.getTableCellRendererComponent(t, "", s, false, r, c);
                boolean on = Boolean.TRUE.equals(v);
                l.setIcon(Categories.icon(on ? "favorites-filled" : "favorites", on ? ACCENT : DIM, 16));
                l.setHorizontalAlignment(SwingConstants.CENTER);
                l.setToolTipText(on ? PatchbayLauncher.t("Remove from favourites") : PatchbayLauncher.t("Add to favourites"));
                return l;
            }
        };
    }

    /**
     * Status as a small drawn mark and coloured text; the value is "kind|label" with kind update (red dot),
     * installed (tick), new (plus), off (cross: can't run here) or active (accent dot).
     */
    static TableCellRenderer pillCells() {
        return new TableCellRenderer() {
            private final Status cell = new Status();
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                String[] parts = v == null ? new String[] { "", "" } : v.toString().split("\\|", 2);
                cell.kind = parts[0];
                cell.text = parts.length > 1 ? parts[1] : "";
                cell.setBackground(s ? ACCENT_SEL : WELL);
                cell.setToolTipText(cell.text.isEmpty() ? null : cell.text);
                return cell;
            }
        };
    }

    static Color statusColor(String kind) {
        return switch (kind) { case "update" -> UPDATE; case "active" -> ACCENT; case "installed" -> SOFT; case "off" -> DIM;
            case "removed" -> ACCENT_SOFT; case "withdrawn" -> FAULT_TEXT; default -> MUTED; };
    }

    /** The mark before a status: dot, tick, plus or cross, drawn so it never depends on a font's glyphs. */
    static void paintMark(Graphics2D g2, String kind, int x, int cy, Color color) {
        if (rack() && paintLamp(g2, kind, x, cy)) return;
        g2.setColor(color);
        switch (kind) {
            case "update", "active" -> g2.fillOval(x + 1, cy - 4, 8, 8);
            case "installed" -> {
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[] { x, x + 3, x + 9 }, new int[] { cy, cy + 3, cy - 4 }, 3);
            }
            case "off" -> {
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(x + 1, cy - 4, x + 8, cy + 3);
                g2.drawLine(x + 8, cy - 4, x + 1, cy + 3);
            }
            case "bundled" -> { // a small dot: part of Patchbay
                g2.fillOval(x + 3, cy - 2, 5, 5);
            }
            case "outside" -> { // a short dash: installed, but no source offers it
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(x + 2, cy, x + 8, cy);
            }
            case "removed", "withdrawn" -> { // an exclamation mark: gone from its repository
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(x + 5, cy - 5, x + 5, cy + 1);
                g2.fillOval(x + 4, cy + 3, 3, 3);
            }
            default -> {
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(x + 1, cy, x + 9, cy);
                g2.drawLine(x + 5, cy - 4, x + 5, cy + 4);
            }
        }
    }

    /**
     * On the rack, the states a lamp can show: lit green (switched on or installed) or amber (an update), dark (switched off) and an empty ring
     * (installed, no source offers it). False for the others, which keep their marks.
     */
    private static boolean paintLamp(Graphics2D g2, String kind, int x, int cy) {
        int d = 9, lx = x + 1, ly = cy - d / 2;
        switch (kind) {
            case "active", "update", "installed" -> {
                Color lit = kind.equals("update") ? ACCENT : lampOn(); // switched on: green; an update: amber
                g2.setColor(new Color(lit.getRed(), lit.getGreen(), lit.getBlue(), 55));
                g2.fillOval(lx - 3, ly - 3, d + 6, d + 6);
                g2.setColor(lit);
                g2.fillOval(lx, ly, d, d);
            }
            case "off" -> {
                g2.setColor(new Color(0x2A2B2D));
                g2.fillOval(lx, ly, d, d);
                g2.setColor(new Color(0, 0, 0, 180));
                g2.drawArc(lx, ly, d - 1, d - 1, 20, 140);
            }
            case "outside" -> {
                g2.setColor(MUTED);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawOval(lx, ly, d - 1, d - 1);
            }
            default -> { return false; }
        }
        return true;
    }

    /**
     * Author: a drop-down of the GitHub accounts the listed items come from (a source's owner), first "All
     * authors"; the choice is kept under a settings key and comes back when that author is listed again.
     */
    static final class AuthorBox extends JComboBox<String> {
        private final String key;
        private boolean filling;

        AuthorBox(String settingsKey, Runnable changed) {
            key = settingsKey;
            addItem(PatchbayLauncher.t("All authors"));
            setPreferredSize(new Dimension(150, 32));
            getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Author"));
            setToolTipText(PatchbayLauncher.t("Author"));
            addActionListener(e -> {
                if (filling) return;
                I18n.remember(key, getSelectedIndex() <= 0 ? "" : (String) getSelectedItem());
                changed.run();
            });
        }

        /** The listed authors, sorted ignoring case; the remembered one is chosen when it is among them. */
        void refill(java.util.Collection<String> owners) {
            java.util.TreeSet<String> sorted = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String o : owners) if (o != null && !o.isEmpty()) sorted.add(o);
            java.util.List<String> names = new java.util.ArrayList<>(sorted);
            java.util.List<String> now = new java.util.ArrayList<>();
            for (int i = 1; i < getItemCount(); i++) now.add(getItemAt(i));
            if (now.equals(names)) return;
            filling = true;
            while (getItemCount() > 1) removeItemAt(1);
            for (String n : names) addItem(n);
            String saved = I18n.setting(key);
            setSelectedIndex(saved != null && names.contains(saved) ? names.indexOf(saved) + 1 : 0);
            filling = false;
        }

        /** Whether an item of this owner is shown: always with "All authors", else only the chosen one's. */
        boolean accepts(String owner) {
            if (getSelectedIndex() > 0) return getSelectedItem().equals(owner);
            String saved = I18n.setting(key); // before the list is filled, the remembered choice already holds
            return saved == null || saved.isEmpty() || getItemCount() > 1 || saved.equals(owner);
        }
    }

    /** The owner part of "owner/name", or "" for none. */
    static String owner(String repo) {
        if (repo == null) return "";
        int slash = repo.indexOf('/');
        return slash < 0 ? repo : repo.substring(0, slash);
    }

    /**
     * The rack's faceplate behind the whole window: black brushed metal, a vertical grain of hairlines, lit from
     * above. Plain page panels are made see-through over it (see seeThrough); cards, lists and fields stay solid.
     */
    static final class Faceplate extends JPanel {
        private static final TexturePaint GRAIN;
        static {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(2, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, new Color(255, 255, 255, 7).getRGB());
            img.setRGB(1, 0, new Color(0, 0, 0, 46).getRGB());
            GRAIN = new TexturePaint(img, new Rectangle(0, 0, 2, 1));
        }

        Faceplate(LayoutManager layout) { super(layout); setOpaque(true); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            int w = getWidth(), h = getHeight();
            g2.setPaint(new LinearGradientPaint(0, 0, 0, h, new float[] { 0f, .22f, 1f },
                new Color[] { new Color(0x222427), new Color(0x131416), new Color(0x0E0F10) }));
            g2.fillRect(0, 0, w, h);
            g2.setPaint(GRAIN);
            g2.fillRect(0, 0, w, h);
            g2.dispose();
        }
    }

    private static boolean seeThroughOn;

    /**
     * On the rack, every plain page panel (a JPanel or an empty viewport in the page colour) is made see-through,
     * also the ones built later, so the faceplate shows behind the pages; anything with its own colour stays solid.
     */
    static void seeThrough(Component root) {
        clear(root);
        if (seeThroughOn || GraphicsEnvironment.isHeadless()) return;
        seeThroughOn = true;
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            if (rack() && e instanceof java.awt.event.ContainerEvent ce && ce.getID() == java.awt.event.ContainerEvent.COMPONENT_ADDED) clear(ce.getChild());
        }, AWTEvent.CONTAINER_EVENT_MASK);
    }

    private static void clear(Component c) {
        if (!rack()) return;
        boolean plain = c.getBackground() != null && c.getBackground().getRGB() == WELL.getRGB();
        if (plain && c instanceof JPanel p && !(p instanceof Faceplate)) p.setOpaque(false);
        if (plain && c instanceof JViewport v && !(v.getView() instanceof JTable) && !(v.getView() instanceof JList)) v.setOpaque(false);
        if (plain && c instanceof JScrollPane sp) sp.setOpaque(false);
        if (c instanceof Container k) for (Component child : k.getComponents()) clear(child);
    }

    /**
     * A rack ear down one side of the window: a strip of machined aluminium, lit from the left, with a screw near
     * the top and the bottom. Decoration only.
     */
    static final class Ear extends JComponent {
        private final boolean left;
        Ear(boolean left) { this.left = left; setPreferredSize(new Dimension(22, 0)); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            Color a = new Color(0x8A8D91), b = new Color(0xD4D6D9), c = new Color(0x9EA1A5);
            g2.setPaint(new LinearGradientPaint(0, 0, w, 0, new float[] { 0f, left ? .4f : .6f, 1f }, left ? new Color[] { c, b, a } : new Color[] { a, b, c }));
            g2.fillRect(0, 0, w, h);
            g2.setColor(new Color(0, 0, 0, 90));
            g2.drawLine(left ? w - 1 : 0, 0, left ? w - 1 : 0, h);
            for (int y : new int[] { 22, h - 32 }) {
                int s = 10, x = (w - s) / 2;
                g2.setPaint(new RadialGradientPaint(x + s * .35f, y + s * .3f, s, new float[] { 0f, 1f }, new Color[] { new Color(0xF2F2F0), new Color(0x6D7074) }));
                g2.fillOval(x, y, s, s);
                g2.setColor(new Color(0x3A3C40));
                g2.drawLine(x + 2, y + s / 2, x + s - 2, y + s / 2); // the slot
            }
            g2.dispose();
        }
    }

    private static final class Status extends JComponent {
        String kind = "", text = "";
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setColor(getBackground());
            g2.fillRect(0, 0, getWidth(), getHeight());
            if (text.isEmpty()) { g2.dispose(); return; }
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Color color = statusColor(kind);
            int cy = getHeight() / 2, x = 10;
            paintMark(g2, kind, x, cy, color);
            g2.setFont(kind.equals("update") || kind.equals("active") ? medium(13f) : text(13f));
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(color);
            String shown = text;
            int room = getWidth() - x - 16 - 6;
            if (fm.stringWidth(shown) > room) {
                while (shown.length() > 1 && fm.stringWidth(shown + "…") > room) shown = shown.substring(0, shown.length() - 1);
                shown += "…";
            }
            g2.drawString(shown, x + 16, cy + (fm.getAscent() - fm.getDescent()) / 2);
            g2.dispose();
        }
    }

    /** A column of details that scrolls when it is taller than its place, without a frame and following the width. */
    static JScrollPane scrolling(JComponent col) {
        Column holder = new Column();
        col.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.add(col);
        JScrollPane s = new JScrollPane(holder, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        s.setBorder(BorderFactory.createEmptyBorder());
        s.setOpaque(false);
        s.getViewport().setOpaque(false);
        s.getVerticalScrollBar().setUnitIncrement(16);
        return s;
    }

    /** A scroll pane with a hairline frame, for tables and lists. */
    static JScrollPane framed(JComponent inside) {
        JScrollPane s = new JScrollPane(inside);
        s.setBorder(BorderFactory.createLineBorder(EDGE));
        s.getViewport().setBackground(WELL);
        return s;
    }

    /**
     * The note on a mod or device gone from its repository: withdrawn by its author because of problems
     * (with the reason), or just removed. thisOne names it as the sentence starts: "Ten mod" / "This mod".
     */
    static JComponent goneNote(boolean withdrawn, String reason, String thisOne, int width) {
        JPanel box = new Card(new BorderLayout(0, 6), WELL);
        Color edge = withdrawn ? FAULT_TEXT : ACCENT_SOFT;
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(edge, 1, true), new EmptyBorder(10, 10, 10, 10)));
        box.add(label(withdrawn ? "!  " + PatchbayLauncher.t("Withdrawn by its author because of problems")
            : "!  " + PatchbayLauncher.t("Removed from the repository"), bold(13f), edge), BorderLayout.NORTH);
        String text = withdrawn
            ? (reason == null || reason.isBlank() ? "" : reason + " ") + PatchbayLauncher.t("Best switch it off or uninstall it.")
            : thisOne + PatchbayLauncher.t(" still works, but won't get updates. You can keep it or uninstall it.");
        box.add(wrapped(text, width, SOFT, 13f), BorderLayout.CENTER);
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
        return box;
    }

    /** The note on an installed mod no enabled source offers: added by hand, or its repository is gone. */
    static JComponent outsideNote(int width) {
        JPanel box = new Card(new BorderLayout(0, 6), WELL);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE, 1, true), new EmptyBorder(10, 10, 10, 10)));
        box.add(label(PatchbayLauncher.t("Not in your sources"), bold(13f), TEXT), BorderLayout.NORTH);
        box.add(wrapped(PatchbayLauncher.t("No source you have switched on offers this mod: it was added by hand, or its repository is gone. It still works, but the launcher won't update it."), width, SOFT, 13f), BorderLayout.CENTER);
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
        return box;
    }

    /** The note for a mod that came with Patchbay: keep it, others need it. */
    static JComponent bundledNote(int width) {
        JPanel box = new Card(new BorderLayout(0, 6), WELL);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE, 1, true), new EmptyBorder(10, 10, 10, 10)));
        box.add(label(PatchbayLauncher.t("Part of Patchbay"), bold(13f), TEXT), BorderLayout.NORTH);
        box.add(wrapped(PatchbayLauncher.t("This mod came with Patchbay. Other mods, devices or themes need it, so keep it. It is updated with a new Patchbay version."), width, SOFT, 13f), BorderLayout.CENTER);
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
        return box;
    }

    /** Key/value lines (Author, Available, Source…) between two hairlines. */
    static JPanel facts(String[][] rows) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, LINE), new EmptyBorder(10, 0, 10, 0)));
        GridBagConstraints g = new GridBagConstraints();
        g.anchor = GridBagConstraints.NORTHWEST;
        g.insets = new Insets(3, 0, 3, 12);
        for (int i = 0; i < rows.length; i++) {
            g.gridy = i;
            g.gridx = 0; g.weightx = 0;
            p.add(label(rows[i][0], text(13f), MUTED), g);
            g.gridx = 1; g.weightx = 1;
            boolean monoValue = rows[i].length > 2;
            // long values ("Bitwig 6.1.7 · Windows", "owner/repository") wrap instead of ending in "…"
            JLabel value = monoValue ? label(rows[i][1], mono(12f), TEXT)
                : wrapped(rows[i][1].replace("/", "/\u200B"), 104, TEXT, 13f);
            value.setToolTipText(rows[i][1]);
            g.fill = GridBagConstraints.HORIZONTAL;
            p.add(value, g);
            g.fill = GridBagConstraints.NONE;
        }
        return p;
    }
}
