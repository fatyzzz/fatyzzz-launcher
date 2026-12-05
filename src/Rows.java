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

    static String updateWord() { return PatchbayLauncher.t("Update"); }
    static String installWord() { return PatchbayLauncher.t("Install"); }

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
        private boolean selected, star, first, hover;
        private JTable table;
        private int row;

        Cells(IntFunction<Look> looks, IntPredicate starred, BooleanSupplier busy) {
            this.looks = looks;
            this.starred = starred;
            this.busy = busy;
        }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
            table = t;
            row = r;
            look = looks.apply(r);
            role = starred == null ? c + 1 : c;
            first = c == 0;
            selected = s;
            star = starred != null && starred.test(r);
            hover = Integer.valueOf(r).equals(t.getClientProperty("hoverRow"));
            setToolTipText(switch (role) {
                case 0 -> star ? PatchbayLauncher.t("Remove from favourites") : PatchbayLauncher.t("Add to favourites");
                case 1 -> look.fault() || look.second().isEmpty() ? (look.fault() ? look.second() : look.name()) : look.name() + " — " + look.second();
                case 3 -> look.tip();
                default -> null;
            });
            return this;
        }

        private void key(Graphics2D g2, String word, int x, boolean accent) {
            int w = keyWidth(this, word), y = (getHeight() - KEY_H) / 2, arc = KEY_H;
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
            g2.setColor(Theme.rowFill(table, row, selected));
            g2.fillRect(0, 0, w, h);
            if (selected && first) { g2.setColor(Theme.ACCENT); g2.fillRect(0, 0, 2, h); } // the selected row's accent edge
            boolean dim = look.dim();
            switch (role) {
                case 0 -> { // the star of a row that is not a favourite shows only under the pointer
                    if (star || hover) Categories.icon(star ? "favorites-filled" : "favorites", star ? Theme.ACCENT : Theme.MUTED, 18).paintIcon(this, g2, (w - 18) / 2 + 1, (h - 18) / 2);
                }
                case 1 -> {
                    String part = look.chip() == null ? "" : look.chip();
                    Color colour = dim ? Theme.DIM : look.chipColour();
                    int icon = look.chipIcon() == null ? 0 : 16;
                    g2.setFont(Theme.text(11f));
                    FontMetrics cm = g2.getFontMetrics();
                    int chipW = part.isEmpty() ? 0 : cm.stringWidth(part) + 16 + icon, x = first ? 12 : 8;
                    g2.setFont(Theme.medium(13f));
                    FontMetrics fm = g2.getFontMetrics();
                    int base = (h + fm.getAscent() - fm.getDescent()) / 2; // one line a row: name, pill, then the rest muted
                    String shown = fit(look.name(), fm, Math.max(40, w - x - chipW - 16));
                    g2.setColor(dim ? Theme.MUTED : Theme.STRONG);
                    g2.drawString(shown, x, base);
                    int end = x + fm.stringWidth(shown);
                    if (chipW > 0) { // the category or kind: a small pill in its colour, with its icon
                        int cx = end + 8, cy = (h - 18) / 2;
                        end = cx + chipW;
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
                    int room = w - end - 20;
                    second = second.isEmpty() ? by : fit(second, sm, Math.max(40, room - byW)) + (by.isEmpty() ? "" : " · " + by);
                    g2.setColor(look.fault() ? Theme.FAULT_TEXT : dim ? Theme.DIM : Theme.MUTED);
                    if (room > (look.fault() ? 40 : 140)) g2.drawString(fit(second, sm, room), end + 12, base); // the whole text in the tooltip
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
        table.setRowHeight(36); // compact: one line a row
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        int n = table.getColumnCount();
        for (int c = 0; c < n; c++) table.getColumnModel().getColumn(c).setCellRenderer(cells);
        if (star) fix(table, 0, 34);
        table.getColumnModel().getColumn(n - 3).setPreferredWidth(320);
        fix(table, n - 2, 130);
        fix(table, n - 1, endWidth(table));
        table.getInputMap(JComponent.WHEN_FOCUSED).put(
            KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_A, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "selectAll");
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "clearSelection");
        java.awt.event.MouseAdapter hover = new java.awt.event.MouseAdapter() {
            @Override public void mouseMoved(java.awt.event.MouseEvent e) {
                int r = table.rowAtPoint(e.getPoint());
                table.setCursor(Cursor.getPredefinedCursor(star && r >= 0 && table.columnAtPoint(e.getPoint()) == 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                if (!Integer.valueOf(r).equals(table.getClientProperty("hoverRow"))) { table.putClientProperty("hoverRow", r); table.repaint(); }
            }
            @Override public void mouseExited(java.awt.event.MouseEvent e) { table.putClientProperty("hoverRow", -1); table.repaint(); }
        };
        table.addMouseMotionListener(hover);
        table.addMouseListener(hover);
        Theme.rehover(table, hover);
    }

    static void fix(JTable table, int column, int width) {
        table.getColumnModel().getColumn(column).setMinWidth(width);
        table.getColumnModel().getColumn(column).setMaxWidth(width);
        table.getColumnModel().getColumn(column).setPreferredWidth(width);
    }

    /** The version column: room for the text alone, or for the text and its Update key. */
    static void versionWidth(JTable table, boolean updates) { fix(table, table.getColumnCount() - 2, updates ? 250 : 130); }

    /** A quiet link: "Select all" (every row the list shows now), or "Clear selection (N)" while several rows are selected. */
    static JButton selectAll(JTable table) {
        JButton b = Theme.button(PatchbayLauncher.t("Select all"), "link");
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText(Platform.MAC ? "Cmd+A, Esc" : "Ctrl+A, Esc");
        b.addActionListener(e -> {
            if (table.getSelectedRowCount() > 1) table.clearSelection();
            else if (table.getRowCount() > 0) { table.selectAll(); table.requestFocusInWindow(); }
        });
        table.getSelectionModel().addListSelectionListener(e -> {
            int n = table.getSelectedRowCount();
            b.setText(n > 1 ? PatchbayLauncher.t("Clear selection ({n})").replace("{n}", String.valueOf(n)) : PatchbayLauncher.t("Select all"));
        });
        return b;
    }

    /** A right-click on a row opens the menu made for the selection; a row that was not selected becomes the selection first. */
    static void menuOn(JTable table, java.util.function.Supplier<JPopupMenu> menu) {
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { open(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { open(e); }
            private void open(java.awt.event.MouseEvent e) {
                int r = table.rowAtPoint(e.getPoint());
                if (!e.isPopupTrigger() || r < 0) return;
                if (!table.isRowSelected(r)) table.setRowSelectionInterval(r, r);
                JPopupMenu m = menu.get();
                if (m.getComponentCount() > 0) m.show(table, e.getX(), e.getY());
            }
        });
    }

    static void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(text), null);
    }

    /** "Words" for one row, "Words (3)" for several. */
    static String counted(String words, int n) { return n > 1 ? words + " (" + n + ")" : words; }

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
                case SidePanel.ALL -> new SidePanel.Entry(key, PatchbayLauncher.t("All"), Categories.icon("all", Theme.TEXT, 20), n);
                case INSTALLED -> new SidePanel.Entry(key, PatchbayLauncher.t("Installed"), Theme.glyph("installed", Theme.SOFT), n);
                case UPDATES -> new SidePanel.Entry(key, PatchbayLauncher.t("Updates"), Theme.glyph("update", n > 0 ? Theme.ACCENT : Theme.DIM), n);
                case PROBLEMS -> new SidePanel.Entry(key, PatchbayLauncher.t("Problems"), Theme.glyph("problem", n > 0 ? Theme.FAULT_TEXT : Theme.DIM), n);
                case NEW -> new SidePanel.Entry(key, PatchbayLauncher.t("Not installed"), Theme.glyph("new", Theme.SOFT), n);
                default -> new SidePanel.Entry(key, PatchbayLauncher.t("Favourites"), Categories.icon("favorites", Theme.ACCENT, 20), n);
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

    /** The framed table, with a quiet line in it while it has no rows. */
    private static JComponent saysEmpty(JTable table) {
        return new JLayer<>(Theme.framed(table), new javax.swing.plaf.LayerUI<>() {
            @Override public void paint(Graphics g, JComponent c) {
                super.paint(g, c);
                if (table.getRowCount() > 0 || !table.isShowing() || Boolean.TRUE.equals(table.getClientProperty("launcher.busy"))) return;
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setFont(Theme.text(13f));
                g2.setColor(Theme.MUTED);
                String line = PatchbayLauncher.t("Nothing here. Try another list or search, or find more in Browse.");
                int w = g2.getFontMetrics().stringWidth(line), top = SwingUtilities.convertPoint(table, 0, 0, c).y;
                g2.drawString(Cells.fit(line, g2.getFontMetrics(), c.getWidth() - 32), Math.max(16, (c.getWidth() - w) / 2), Math.max(top, 0) + 40);
                g2.dispose();
            }
        });
    }

    /** The framed table with the bars (problems, batch actions) stacked over it. */
    static JComponent listWith(JTable table, JComponent... bars) { return listWith(table, null, bars); }

    /** As above, with the store in the list's place while Browse is on (Store.browse); null for none. */
    static JComponent listWith(JTable table, Store store, JComponent... bars) {
        JPanel stack = new JPanel();
        stack.setOpaque(false);
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        for (JComponent b : bars) stack.add(b);
        JPanel list = new JPanel(new BorderLayout());
        list.setOpaque(false);
        list.add(stack, BorderLayout.NORTH);
        if (store == null) list.add(saysEmpty(table), BorderLayout.CENTER);
        else {
            JPanel views = new JPanel(new CardLayout());
            views.setOpaque(false);
            views.add(saysEmpty(table), "list");
            views.add(store, "store");
            list.add(views, BorderLayout.CENTER);
        }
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
        return Theme.split(tools, atListEdge, list, null, atEdge, details, status, null, null, leds);
    }
}
