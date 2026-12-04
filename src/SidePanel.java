import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.function.Consumer;

/**
 * The side panel beside a list (Mods, Devices): All, Favourites, then each category with its icon and how many
 * it holds. A click shows only that part of the list. « folds the panel down to its icons (each says its name
 * and count on hovering), » opens it again; the fold is remembered, the list always starts on All. When the list beside has
 * too little room, the panel folds to its icons by itself until there is room again.
 */
final class SidePanel extends JPanel {
    record Entry(String key, String label, Icon icon, int count) { }

    static final String ALL = "all", FAVOURITES = "favourites";
    private static final int WIDE = 186, NARROW = 48, ROW = 32;
    /** The width the list needs beside the open panel to show its names in full. */
    private static final int ROOM = 620;

    private final String setting;
    private final Consumer<String> picked;
    private final JPanel items = new JPanel();
    /** The first line of the list: folds and opens the panel, in line with the categories under it. */
    private final FoldRow fold = new FoldRow();
    /** narrow: folded by the user (remembered); tight: folded because the list has too little room; opened: unfolded by hand while tight. */
    private boolean narrow, tight, opened;
    private String selected;
    /** The width shown now; it slides to the target when the panel folds or opens. */
    private int width = -1;
    private final Timer slide = new Timer(15, null);
    private final JScrollPane scroll;

    /** setting: the prefix the fold and the choice are remembered under; picked runs with the chosen key. */
    SidePanel(String setting, Consumer<String> picked) {
        super(new BorderLayout());
        this.setting = setting;
        this.picked = picked;
        narrow = "true".equals(I18n.setting(setting + "Narrow"));
        selected = ALL; // every start opens on All; a remembered Updates or category looked like an empty or cut list
        setOpaque(false);
        items.setOpaque(false);
        items.setLayout(new BoxLayout(items, BoxLayout.Y_AXIS));
        slide.addActionListener(e -> {
            int target = target(), step = Math.max(2, Math.abs(target - width) / 3); // eases out
            width = width < target ? Math.min(target, width + step) : Math.max(target, width - step);
            if (width == target) slide.stop();
            revalidate();
            repaint();
        });
        JPanel card = new Theme.Card(new BorderLayout(), Theme.FRAME);
        card.setBorder(new EmptyBorder(8, 6, 8, 6));
        scroll = new JScrollPane(items, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        card.add(scroll, BorderLayout.CENTER);
        add(card, BorderLayout.CENTER);
        items.add(fold);
        relayout();
    }

    private boolean folded() { return narrow || tight && !opened; }

    private int target() { return folded() ? NARROW + 12 : WIDE; }

    /** Names show only once the panel is wide enough for them, so they never squeeze while it slides. */
    private boolean wide() { return (width < 0 ? target() : width) > NARROW + 60; }

    private void toggle() {
        if (folded() && !narrow) opened = true;
        else if (folded()) narrow = false;
        else { narrow = true; opened = false; }
        I18n.remember(setting + "Narrow", Boolean.toString(narrow));
        relayout();
    }

    private void relayout() {
        fold.update();
        // folded, the bar would push the icons off their column: the wheel still scrolls
        scroll.getVerticalScrollBar().setPreferredSize(folded() ? new Dimension(0, 0) : null);
        if (width < 0 || !isShowing()) { width = target(); revalidate(); repaint(); }
        else slide.start();
    }

    /** The list beside has too little room for its names: the panel folds to its icons until there is room again. */
    void setTight(boolean t) {
        if (t == tight) return;
        tight = t;
        if (!t) opened = false;
        relayout();
    }

    static String categoryKey(String category) { return "category:" + category; }

    /** All and Favourites with their counts. */
    static List<Entry> top(int all, int favourites) {
        return List.of(
            new Entry(ALL, PatchbayLauncher.t("All"), Categories.icon("all", Theme.TEXT, 20), all),
            new Entry(FAVOURITES, PatchbayLauncher.t("Favourites"), Categories.icon("favorites", Theme.ACCENT, 20), favourites));
    }

    /** The panel at the list's left, the list beside it. */
    static JComponent beside(SidePanel side, JComponent list) {
        JPanel both = new JPanel(new BorderLayout(12, 0));
        both.setOpaque(false);
        both.add(side, BorderLayout.WEST);
        both.add(list, BorderLayout.CENTER);
        both.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { side.setTight(both.getWidth() - WIDE - 12 < ROOM); }
        });
        return both;
    }

    /** The starred keys kept under this setting (one comma-separated line). */
    static java.util.Set<String> favourites(String setting) {
        java.util.Set<String> out = new java.util.HashSet<>();
        String kept = I18n.setting(setting);
        if (kept != null) for (String k : kept.split(",")) if (!k.isBlank()) out.add(k);
        return out;
    }

    /** A click on the star column turns the row's star on or off, remembers it and runs changed. */
    static void starClicks(JTable table, int column, java.util.function.IntFunction<String> keyOf, java.util.Set<String> starred, String setting, Runnable changed) {
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
                if (r < 0 || c < 0 || table.convertColumnIndexToModel(c) != column || !SwingUtilities.isLeftMouseButton(e)) return;
                String key = keyOf.apply(table.convertRowIndexToModel(r));
                if (!starred.remove(key)) starred.add(key);
                I18n.remember(setting, String.join(",", new java.util.TreeSet<>(starred)));
                changed.run();
            }
        });
    }

    @Override public Dimension getPreferredSize() { return new Dimension(width < 0 ? target() : width, super.getPreferredSize().height); }
    @Override public Dimension getMinimumSize() { return getPreferredSize(); }

    /** The chosen key: ALL, FAVOURITES or a category's key. */
    String selected() { return selected; }

    /** Shows these entries: top ones (All, Favourites), a line, then the categories. A choice that is gone falls back to All. */
    void show(List<Entry> top, List<Entry> categories) {
        items.removeAll();
        items.add(fold);
        boolean known = false;
        for (Entry e : top) { items.add(new Item(e)); known |= e.key().equals(selected); }
        JComponent line = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(Theme.EDGE);
                g.fillRect(4, getHeight() / 2, getWidth() - 8, 1);
            }
        };
        line.setPreferredSize(new Dimension(10, 13));
        line.setMaximumSize(new Dimension(Integer.MAX_VALUE, 13));
        line.setAlignmentX(LEFT_ALIGNMENT);
        if (!categories.isEmpty()) items.add(line);
        for (Entry e : categories) { items.add(new Item(e)); known |= e.key().equals(selected); }
        if (!known) selected = ALL;
        items.revalidate();
        items.repaint();
    }

    /** Shows this list, as a click on its line does (the Problems banner). */
    void choose(String key) { pick(key); }

    private void pick(String key) {
        selected = key;
        items.repaint();
        picked.accept(key);
    }

    /** One line: the icon, the name and the count; only the icon while the panel is folded. */
    private final class Item extends JPanel {
        private final Entry entry;
        private boolean over;

        Item(Entry entry) {
            this.entry = entry;
            setOpaque(false);
            setAlignmentX(LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW));
            setPreferredSize(new Dimension(10, ROW));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(entry.label() + " · " + entry.count());
            getAccessibleContext().setAccessibleName(entry.label() + ", " + entry.count());
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { pick(entry.key()); }
                @Override public void mouseEntered(MouseEvent e) { over = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { over = false; repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            boolean on = entry.key().equals(selected);
            if (on || over) {
                g2.setColor(on ? Theme.CONTROL_HOVER : Theme.CONTROL);
                g2.fillRoundRect(0, 1, getWidth(), getHeight() - 2, Theme.pill(getHeight() - 2, 8), Theme.pill(getHeight() - 2, 8));
            }
            // the icon keeps its place folded or open: centred in the folded width, so nothing jumps while it slides
            int iconX = ICON_CENTRE - entry.icon().getIconWidth() / 2;
            entry.icon().paintIcon(this, g2, iconX, (getHeight() - entry.icon().getIconHeight()) / 2);
            if (wide()) {
                g2.setFont(on ? Theme.bold(13f) : Theme.text(13f));
                FontMetrics fm = g2.getFontMetrics();
                int base = (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
                String count = String.valueOf(entry.count());
                g2.setFont(Theme.mono(11f));
                int countW = g2.getFontMetrics().stringWidth(count);
                g2.setColor(Theme.MUTED);
                g2.drawString(count, getWidth() - 8 - countW, base);
                g2.setFont(on ? Theme.bold(13f) : Theme.text(13f));
                g2.setColor(Theme.TEXT);
                int room = getWidth() - 8 - countW - 8 - LABEL_X;
                String label = entry.label();
                while (label.length() > 1 && fm.stringWidth(label) > room) label = label.substring(0, label.length() - 2) + "…";
                g2.drawString(label, LABEL_X, base);
            }
            g2.dispose();
        }
    }

    /** Where every icon's middle sits (the middle of the folded panel's lines) and where the names start. */
    private static final int ICON_CENTRE = NARROW / 2, LABEL_X = NARROW / 2 + 18;

    /** The fold line: a chevron in the icons' column, "CATEGORIES" beside it while open. */
    private final class FoldRow extends JPanel {
        private boolean over;

        FoldRow() {
            setOpaque(false);
            setAlignmentX(LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW));
            setPreferredSize(new Dimension(10, ROW));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFocusable(true);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { toggle(); }
                @Override public void mouseEntered(MouseEvent e) { over = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { over = false; repaint(); }
            });
            getInputMap().put(KeyStroke.getKeyStroke("SPACE"), "fold");
            getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "fold");
            getActionMap().put("fold", new AbstractAction() { @Override public void actionPerformed(java.awt.event.ActionEvent e) { toggle(); } });
        }

        void update() {
            String tip = folded() ? PatchbayLauncher.t("Open the panel") : PatchbayLauncher.t("Fold the panel to icons");
            setToolTipText(tip);
            getAccessibleContext().setAccessibleName(tip);
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            if (over) {
                g2.setColor(Theme.CONTROL);
                g2.fillRoundRect(0, 1, getWidth(), getHeight() - 2, Theme.pill(getHeight() - 2, 8), Theme.pill(getHeight() - 2, 8));
            }
            if (isFocusOwner()) {
                g2.setColor(Theme.ACCENT);
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(1, 2, getWidth() - 3, getHeight() - 5, 8, 8);
            }
            // a chevron pointing where the panel will go: left to fold, right to open
            int cy = getHeight() / 2, cx = ICON_CENTRE, d = folded() ? 1 : -1;
            g2.setColor(over ? Theme.TEXT : Theme.MUTED);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawPolyline(new int[] { cx - 2 * d, cx + 2 * d, cx - 2 * d }, new int[] { cy - 4, cy, cy + 4 }, 3);
            if (wide()) {
                g2.setFont(Theme.bold(11f));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(Theme.caps(PatchbayLauncher.t("Categories")), LABEL_X, (getHeight() + fm.getAscent() - fm.getDescent()) / 2);
            }
            g2.dispose();
        }
    }
}
