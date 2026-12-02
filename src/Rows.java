import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;

/**
 * What the Devices and Themes lists share, in the look of the Mods list: two-line rows with a chip, one Version
 * column with an inline Update key, a switch or Install at the right; the smart lists of the side panel; the page
 * with the list beside its details.
 */
final class Rows {
    private Rows() { }

    /** The smart lists at the top of the side panel, beside SidePanel.ALL and FAVOURITES (the keys the Mods list uses). */
    static final String INSTALLED = "installed", UPDATES = "updates", PROBLEMS = "problems", NEW = "new";
    /** What a row ends with: nothing, a switch (on or off), or an Install key. */
    static final int NONE = 0, ON = 1, OFF = 2, INSTALL = 3;
    static final int KEY_H = 24;

    /**
     * One row as it is painted. chipIcon is an icon's name in res/icons or null; fault paints the second line as a
     * problem; dim greys the row; update adds the Update key to the version.
     */
    record Look(String name, String chip, Color chipColour, String chipIcon, String second, String by, boolean fault, boolean dim,
                String version, boolean update, int end, String tip) { }

    static String updateWord() { return PatchbayLauncher.t("Aktualizuj", "Update"); }
    static String installWord() { return PatchbayLauncher.t("Zainstaluj", "Install"); }

    /** The width of a key with this word, for painting it and for finding clicks on it. */
    static int keyWidth(Component c, String word) { return c.getFontMetrics(Theme.medium(12f)).stringWidth(word) + 24; }

    /** The width the last column needs: a switch or the Install key. */
    static int endWidth(Component c) { return Math.max(64, keyWidth(c, installWord()) + 28); }

    /** True when a click at this point of a version cell lands on its Update key. */
    static boolean onUpdateKey(JTable table, java.awt.event.MouseEvent e, int row, int column) {
        Rectangle cell = table.getCellRect(row, column, false);
        return e.getX() >= cell.x + cell.width - keyWidth(table, updateWord()) - 8;
    }

    /**
     * One cell painter for a whole list. The columns are the star (only with starred given), the two lines,
     * the version and the switch or Install.
     */
    static final class Cells extends JComponent implements javax.swing.table.TableCellRenderer {
        private final IntFunction<Look> looks;
        private final IntPredicate starred;
        private final BooleanSupplier busy;
        private Look look;
        private int role;
        private boolean selected, star, first;

        Cells(IntFunction<Look> looks, IntPredicate starred, BooleanSupplier busy) {
            this.looks = looks;
            this.starred = starred;
            this.busy = busy;
        }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
            look = looks.apply(r);
            role = starred == null ? c + 1 : c;
            first = c == 0;
            selected = s;
            star = starred != null && starred.test(r);
            setToolTipText(switch (role) {
                case 0 -> star ? PatchbayLauncher.t("Usuń z ulubionych", "Remove from favourites") : PatchbayLauncher.t("Dodaj do ulubionych", "Add to favourites");
                case 1 -> look.fault() ? look.second() : look.name();
                case 3 -> look.tip();
                default -> null;
            });
            return this;
        }

        private void key(Graphics2D g2, String word, int x, boolean accent) {
            int w = keyWidth(this, word), y = (getHeight() - KEY_H) / 2, arc = Theme.pill(KEY_H, 8);
            boolean off = busy.getAsBoolean();
            g2.setColor(off ? Theme.DISABLED : accent ? Theme.ACCENT : Theme.CONTROL_HOVER);
            g2.fillRoundRect(x, y, w, KEY_H, arc, arc);
            g2.setFont(Theme.medium(12f));
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(off ? Theme.DIM : accent ? Theme.ACCENT_INK : Theme.TEXT);
            g2.drawString(word, x + 12, y + (KEY_H + fm.getAscent() - fm.getDescent()) / 2);
        }

        private static String fit(String s, FontMetrics fm, int room) {
            if (fm.stringWidth(s) <= room) return s;
            int end = s.length();
            while (end > 1 && fm.stringWidth(s.substring(0, end).stripTrailing() + "…") > room) end--;
            return s.substring(0, end).stripTrailing() + "…";
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            g2.setColor(selected ? Theme.ACCENT_SEL : Theme.WELL);
            g2.fillRect(0, 0, w, h);
            if (selected && first) { g2.setColor(Theme.ACCENT); g2.fillRect(0, 0, 2, h); } // the selected row's accent edge
            boolean dim = look.dim();
            switch (role) {
                case 0 -> Categories.icon(star ? "favorites-filled" : "favorites", star ? Theme.ACCENT : Theme.DIM, 16).paintIcon(this, g2, (w - 16) / 2 + 1, (h - 16) / 2);
                case 1 -> {
                    String part = look.chip() == null ? "" : look.chip();
                    Color colour = dim ? Theme.DIM : look.chipColour();
                    int icon = look.chipIcon() == null ? 0 : 16;
                    g2.setFont(Theme.text(11f));
                    FontMetrics cm = g2.getFontMetrics();
                    int chipW = part.isEmpty() ? 0 : cm.stringWidth(part) + 16 + icon, x = first ? 12 : 8;
                    g2.setFont(Theme.medium(14f));
                    FontMetrics fm = g2.getFontMetrics();
                    String shown = fit(look.name(), fm, Math.max(40, w - x - chipW - 16));
                    g2.setColor(dim ? Theme.MUTED : Theme.STRONG);
                    g2.drawString(shown, x, 22);
                    if (chipW > 0) { // the category or kind: a small pill in its colour, with its icon
                        int cx = x + fm.stringWidth(shown) + 8, cy = 9;
                        g2.setColor(new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), Theme.light() ? 30 : 44));
                        g2.fillRoundRect(cx, cy, chipW, 18, 18, 18);
                        if (icon > 0) Categories.icon(look.chipIcon(), colour, 12).paintIcon(this, g2, cx + 7, cy + 3);
                        g2.setFont(Theme.text(11f));
                        g2.setColor(colour);
                        g2.drawString(part, cx + 7 + icon, cy + (18 + cm.getAscent() - cm.getDescent()) / 2);
                    }
                    String second = look.second(), by = look.fault() ? "" : look.by();
                    g2.setFont(Theme.text(12f));
                    FontMetrics sm = g2.getFontMetrics();
                    int byW = by.isEmpty() ? 0 : sm.stringWidth(" · " + by);
                    second = second.isEmpty() ? by : fit(second, sm, Math.max(40, w - x - 12 - byW)) + (by.isEmpty() ? "" : " · " + by);
                    g2.setColor(look.fault() ? Theme.FAULT_TEXT : dim ? Theme.DIM : Theme.MUTED);
                    g2.drawString(fit(second, sm, w - x - 8), x, 41);
                }
                case 2 -> {
                    int keyW = look.update() ? keyWidth(this, updateWord()) + 8 : 0;
                    g2.setFont(Theme.mono(12f));
                    FontMetrics fm = g2.getFontMetrics();
                    g2.setColor(dim ? Theme.DIM : look.update() ? Theme.TEXT : look.end() == INSTALL ? Theme.MUTED : Theme.SOFT);
                    g2.drawString(fit(look.version(), fm, w - 10 - keyW - 4), 10, (h + fm.getAscent() - fm.getDescent()) / 2);
                    if (look.update()) key(g2, updateWord(), w - keyW, true);
                }
                default -> {
                    if (look.end() == ON || look.end() == OFF) Theme.paintSwitch(g2, w - 36 - 14, (h - 20) / 2, look.end() == ON, !busy.getAsBoolean());
                    else if (look.end() == INSTALL) key(g2, installWord(), w - keyWidth(this, installWord()) - 14, false);
                }
            }
            g2.dispose();
        }
    }

    /**
     * Makes a table a list of such rows: its look, multi-select, the painter for every column, the fixed widths
     * (star, version, end), Cmd/Ctrl+A for every row shown.
     */
    static void style(JTable table, Cells cells, boolean star) {
        Theme.styleTable(table);
        table.setRowHeight(52);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        int n = table.getColumnCount();
        for (int c = 0; c < n; c++) table.getColumnModel().getColumn(c).setCellRenderer(cells);
        if (star) fix(table, 0, 34);
        table.getColumnModel().getColumn(n - 3).setPreferredWidth(320);
        fix(table, n - 2, 130);
        fix(table, n - 1, endWidth(table));
        table.getInputMap(JComponent.WHEN_FOCUSED).put(
            KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_A, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "selectAll");
    }

    static void fix(JTable table, int column, int width) {
        table.getColumnModel().getColumn(column).setMinWidth(width);
        table.getColumnModel().getColumn(column).setMaxWidth(width);
    }

    /** The version column: room for the text alone, or for the text and its Update key. */
    static void versionWidth(JTable table, boolean updates) { fix(table, table.getColumnCount() - 2, updates ? 250 : 130); }

    /** "Select all": selects every row the list shows now, so the batch bar works on them. */
    static JButton selectAll(JTable table) {
        JButton b = Theme.button(PatchbayLauncher.t("Zaznacz wszystkie", "Select all"), "secondary");
        b.setToolTipText((Platform.MAC ? "⌘A" : "Ctrl+A"));
        b.addActionListener(e -> { if (table.getRowCount() > 0) { table.selectAll(); table.requestFocusInWindow(); } });
        return b;
    }

    /** Runs changed whenever the text of a search field changes. */
    static void onTyping(JTextField field, Runnable changed) {
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { changed.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { changed.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { }
        });
    }

    /** The side panel's smart lists for these keys (ALL, INSTALLED, UPDATES, PROBLEMS, NEW, FAVOURITES), each with its count. */
    static List<SidePanel.Entry> smartLists(List<String> keys, ToIntFunction<String> count) {
        List<SidePanel.Entry> top = new ArrayList<>();
        for (String key : keys) {
            int n = count.applyAsInt(key);
            top.add(switch (key) {
                case SidePanel.ALL -> new SidePanel.Entry(key, PatchbayLauncher.t("Wszystkie", "All"), Categories.icon("all", Theme.TEXT, 20), n);
                case INSTALLED -> new SidePanel.Entry(key, PatchbayLauncher.t("Zainstalowane", "Installed"), Theme.glyph("installed", Theme.SOFT), n);
                case UPDATES -> new SidePanel.Entry(key, PatchbayLauncher.t("Aktualizacje", "Updates"), Theme.glyph("update", n > 0 ? Theme.ACCENT : Theme.DIM), n);
                case PROBLEMS -> new SidePanel.Entry(key, PatchbayLauncher.t("Problemy", "Problems"), Theme.glyph("problem", n > 0 ? Theme.FAULT_TEXT : Theme.DIM), n);
                case NEW -> new SidePanel.Entry(key, PatchbayLauncher.t("Niezainstalowane", "Not installed"), Theme.glyph("new", Theme.SOFT), n);
                default -> new SidePanel.Entry(key, PatchbayLauncher.t("Ulubione", "Favourites"), Categories.icon("favorites", Theme.ACCENT, 20), n);
            });
        }
        return top;
    }

    /** A bar over the list with the gap under it; hidden until shown. */
    static JComponent spaced(JComponent bar) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(new EmptyBorder(0, 0, 8, 0));
        p.add(bar, BorderLayout.CENTER);
        p.setVisible(false);
        return p;
    }

    /** The framed table with the bars (problems, batch actions) stacked over it. */
    static JComponent listWith(JTable table, JComponent... bars) {
        JPanel stack = new JPanel();
        stack.setOpaque(false);
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        for (JComponent b : bars) stack.add(b);
        JPanel list = new JPanel(new BorderLayout());
        list.setOpaque(false);
        list.add(stack, BorderLayout.NORTH);
        list.add(Theme.framed(table), BorderLayout.CENTER);
        return list;
    }

    /** A small key for the details card and the batch bar. */
    static JButton small(String text, String kind, boolean enabled, Runnable action) {
        JButton b = Theme.button(text, kind);
        b.putClientProperty("small", true);
        b.setEnabled(enabled);
        b.addActionListener(e -> action.run());
        return b;
    }

    /** Small keys in one line of the card. */
    static JPanel keys(List<JButton> keys) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        for (JButton k : keys) {
            if (p.getComponentCount() > 0) p.add(Box.createHorizontalStrut(8));
            p.add(k);
        }
        return p;
    }

    static <T extends JComponent> T left(T c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    /** A line of the card as wide as the card and as tall as it asks. */
    static <T extends JComponent> T line(T c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        return c;
    }

    /** The card's line with the version (or state) in two lines and, when given, the switch at the card's edge. */
    static JPanel stateLine(String top, String under, Theme.Switch sw) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        JPanel text = new JPanel(new GridLayout(0, 1, 0, 2));
        text.setOpaque(false);
        if (top != null && !top.isEmpty()) text.add(Theme.label(top, Theme.mono(13f), Theme.TEXT));
        text.add(Theme.label(under, Theme.text(12f), Theme.MUTED));
        row.add(text, BorderLayout.CENTER);
        if (sw != null) {
            JPanel hold = new JPanel(new GridBagLayout());
            hold.setOpaque(false);
            hold.add(sw);
            row.add(hold, BorderLayout.EAST);
        }
        return line(row);
    }

    /**
     * The list beside its details: over the list the tools and atListEdge (Select all, Update all), over the
     * details atEdge (Refresh); under the list the progress meter and the status. No connection lamp.
     */
    static JSplitPane page(JComponent tools, JComponent atListEdge, JComponent list, JComponent atEdge, JComponent details, JComponent status, JComponent leds) {
        JPanel overList = new JPanel(new BorderLayout(8, 0));
        overList.setOpaque(false);
        overList.add(tools, BorderLayout.CENTER);
        overList.add(atListEdge, BorderLayout.EAST);
        JPanel overDetails = new JPanel(new BorderLayout(8, 0));
        overDetails.setOpaque(false);
        overDetails.add(atEdge, BorderLayout.EAST);
        // both rows are as tall as the taller one, so the list and the details start on one line
        int tall = Math.max(overList.getPreferredSize().height, overDetails.getPreferredSize().height);
        overList.setPreferredSize(new Dimension(overList.getPreferredSize().width, tall));
        overDetails.setPreferredSize(new Dimension(overDetails.getPreferredSize().width, tall));
        JPanel underList = new JPanel(new BorderLayout(12, 0));
        underList.setOpaque(false);
        underList.add(leds, BorderLayout.WEST);
        underList.add(status, BorderLayout.CENTER);
        JPanel left = new JPanel(new BorderLayout(0, 10)) {
            /** Never narrower than the tools over it at their smallest: the details give way instead. */
            @Override public Dimension getMinimumSize() {
                return new Dimension(Math.max(420, tools.getMinimumSize().width + 8 + atListEdge.getPreferredSize().width), 100);
            }
        };
        left.setOpaque(false);
        left.add(overList, BorderLayout.NORTH);
        left.add(list, BorderLayout.CENTER);
        left.add(underList, BorderLayout.SOUTH);
        JPanel right = new JPanel(new BorderLayout(0, 10));
        right.setOpaque(false);
        right.add(overDetails, BorderLayout.NORTH);
        right.add(details, BorderLayout.CENTER);
        right.add(Box.createVerticalStrut(underList.getPreferredSize().height), BorderLayout.SOUTH); // the cards end on one line
        return Theme.split(left, right);
    }
}
