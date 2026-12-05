import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.*;
import javax.swing.border.EmptyBorder;

/**
 * Browse as a store: the rows of a section's list as cards in a grid, a Recommended strip and category chips
 * over it. The cards are the list's own rows and share its selection, so the details card, the batch bar and
 * the right-click menu work as they do for the list.
 */
final class Store extends JPanel {
    /**
     * One card. tag: the category ("" for none) in tagColour; glyph: the icon in res/icons for the drawn tile;
     * downloads: below 0 when the source can't say; state: what the card's key does; picture: loaded in the
     * background, once per pictureKey (null: the drawn tile); notes: release notes or README text already in hand
     * (null for none); made: a line made from what is known (kind, version, compatibility) for when nothing else
     * says anything; updated: the latest release's ISO time, "" when unknown.
     */
    record Card(String name, String tag, Color tagColour, String glyph, String by, String about, long downloads, int state,
                String pictureKey, Supplier<BufferedImage> picture, String notes, String made, String updated) { }
    static final int NONE = 0, INSTALL = 1, INSTALLED = 2, UPDATE = 3;
    /** The narrowest a card gets before a column goes, and the gap between cards. */
    static final int MIN_W = 220, GAP = 14;
    /** A card's text part without a description, and what two lines of description add. */
    private static final int TEXT_H = 130, ABOUT_H = 40, KEY_H = 26, BADGE = 36;

    /**
     * What a card shows under its tag, never nothing: its description; else the first line of its notes; else its
     * full name when the title had to be cut; else the line made from what is known.
     */
    static String aboutShown(String about, String notes, String name, boolean nameCut, String made) {
        String a = firstLine(about), n = firstLine(notes);
        return !a.isEmpty() ? a : !n.isEmpty() ? n : nameCut ? name : made == null ? "" : made;
    }

    /** How long ago an ISO time was, short: "today", "3 d", "2 w", "5 mo", "2 y"; "" when unknown or unreadable. */
    static String ago(String iso, java.time.Instant now) {
        if (iso == null || iso.isBlank()) return "";
        long days;
        try { days = java.time.Duration.between(java.time.Instant.parse(iso), now).toDays(); }
        catch (java.time.format.DateTimeParseException e) { return ""; }
        if (days < 1) return PatchbayLauncher.t("today");
        String[] unit = days < 14 ? new String[] { "{n} d", String.valueOf(days) } : days < 60 ? new String[] { "{n} w", String.valueOf(days / 7) }
            : days < 365 ? new String[] { "{n} mo", String.valueOf(days / 30) } : new String[] { "{n} y", String.valueOf(days / 365) };
        return PatchbayLauncher.t(unit[0]).replace("{n}", unit[1]);
    }

    /** How many cards fit side by side in this width. */
    static int columns(int width) { return Math.max(1, (width + GAP) / (MIN_W + GAP)); }

    /** The first line of a text with something in it, for a card's short description. */
    static String firstLine(String text) {
        if (text == null) return "";
        for (String line : text.split("\\R")) {
            String s = line.replaceAll("^[#>*\\-\\s]+", "").strip();
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    /** "873", "1.2k", "3.4M" downloads; "" when the source can't say. */
    static String shortCount(long n) {
        if (n < 0) return "";
        if (n < 1000) return String.valueOf(n);
        if (n < 1_000_000) return String.format(Locale.ROOT, n < 10_000 ? "%.1fk" : "%.0fk", n / 1000.0).replace(".0k", "k");
        return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0).replace(".0M", "M");
    }

    /** Browse's "Sort by" box, kept per kind (settingsKey): Date added (the default), Recently updated, Popular, Name A–Z. */
    static final class SortBox extends JComboBox<String> {
        static final List<String> KEYS = List.of("added", "updated", "popular", "name");
        private final String key;
        private boolean filling;

        SortBox(String settingsKey, Runnable changed) {
            key = settingsKey;
            for (String s : new String[] { "Date added", "Recently updated", "Popular", "Name A–Z" }) addItem(PatchbayLauncher.t(s));
            setPreferredSize(new Dimension(160, 32));
            getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Sort by"));
            setToolTipText(PatchbayLauncher.t("Sort by"));
            addActionListener(e -> {
                if (filling || getSelectedIndex() < 0) return;
                I18n.remember(key, KEYS.get(getSelectedIndex()));
                changed.run();
            });
            chosen();
        }

        /** The order chosen: the remembered one, else Date added. */
        String chosen() {
            String saved = I18n.setting(key);
            String s = saved != null && KEYS.contains(saved) ? saved : "added";
            if (getSelectedIndex() != KEYS.indexOf(s)) { filling = true; setSelectedIndex(KEYS.indexOf(s)); filling = false; }
            return s;
        }
    }

    /**
     * A SortBox order over any kind of row, newest or most first: added (first release's ISO time), updated (latest
     * release's), popular (downloads, below 0 for unknown) or name; rows the source says nothing about come last, ties go by name.
     */
    static <R> Comparator<R> order(String sort, java.util.function.ToLongFunction<R> downloads, java.util.function.Function<R, String> added,
                                   java.util.function.Function<R, String> updated, java.util.function.Function<R, String> name) {
        java.util.function.Function<R, String> when = r -> Objects.requireNonNullElse((sort.equals("added") ? added : updated).apply(r), "");
        Comparator<R> by = switch (sort) {
            case "popular" -> Comparator.comparing((R r) -> downloads.applyAsLong(r) < 0).thenComparing(Comparator.comparingLong(downloads).reversed());
            case "added", "updated" -> Comparator.comparing((R r) -> when.apply(r).isEmpty()).thenComparing(when, Comparator.reverseOrder());
            default -> (a, b) -> 0;
        };
        return by.thenComparing(name, String.CASE_INSENSITIVE_ORDER);
    }

    private final JTable table;
    private final IntFunction<Card> cardOf;
    private final IntConsumer act;
    private final Supplier<JPopupMenu> menu;
    private final Runnable changed;
    /** The bar over the grid: Sort by, Category, Status and (mods) Works on my Bitwig; under it the filters in force as pills. */
    final SortBox sortBox;
    private final JButton categoryKey = Theme.button(" ", "secondary");
    /** Status (Any, Not installed, Installed, Update available) as chosen in the Status key's menu. */
    private final JComboBox<String> statusBox = new JComboBox<>();
    private final JButton statusKey = Theme.button(" ", "secondary");
    /** Works on my Bitwig, ticked in the Status menu (mods only). */
    private boolean worksOn;
    private final JPanel pills = new Lines(new Wrap(this)), pillsRow = new Lines(new BorderLayout());
    private Theme.AuthorBox authorBox;
    private List<String> pillsShown = List.of();
    private final JPanel sortPart;
    private boolean works, categories;

    /**
     * The list's toolbar (Author, Search, ...) with Browse's Sort by, Category, Status and Works on my Bitwig after it,
     * in one row that wraps when the window is narrow; the store's parts show only in Browse.
     */
    JComponent tools(JComponent toolbar) {
        JPanel row = new Lines(null);
        row.setLayout(new Wrap(row, 100)); // the search field gives up to 100 px before the store's parts take a line of their own
        for (JComponent c : new JComponent[] { toolbar, sortPart, categoryKey, statusKey }) row.add(c);
        row.addComponentListener(new java.awt.event.ComponentAdapter() { // a new width can take another number of lines
            @Override public void componentResized(java.awt.event.ComponentEvent e) { if (row.getPreferredSize().height != row.getHeight()) row.revalidate(); }
        });
        return row;
    }

    /** The store's parts of the toolbar show in Browse only (Category only where there are categories, Works for mods). */
    private void showTools() {
        sortPart.setVisible(shown && kind.equals("mods")); // the sources give devices and themes no downloads or dates to sort by
        statusKey.setVisible(shown);
        categoryKey.setVisible(shown && categories);
    }
    /** "mods", "devices" or "themes": the count's word and the keys the choices are kept under. */
    private final String kind;
    private final Grid grid, strip;
    private final JLabel stripHead = Theme.label(PatchbayLauncher.t("Recommended"), Theme.bold(15f), Theme.STRONG);
    private final JLabel gridHead = Theme.label(" ", Theme.bold(15f), Theme.STRONG);
    private final JLabel empty = Theme.label(" ", Theme.text(14f), Theme.MUTED);
    private final JPanel chips = new JPanel(new Wrap(null));
    private List<String> tags = List.of();
    /** The categories ticked (chips or the Category menu); none: all. */
    private final Set<String> picked = new LinkedHashSet<>();
    private final Map<String, BufferedImage> pictures = new ConcurrentHashMap<>();
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    /** When a picture's fetch last failed (no network): it is asked again a minute later, not never. */
    private final Map<String, Long> failedAt = new ConcurrentHashMap<>();
    /** Pictures arrive one by one: the cards are laid out again once they pause, not for each. */
    private final javax.swing.Timer refreshSoon = new javax.swing.Timer(150, e -> refresh());
    /** quiet: Clear all is resetting several filters, which refilter once at the end; busy: the cards' keys can't be pressed now. */
    private boolean quiet, busy;
    /** What the empty list says; null: the usual "nothing here". */
    private String emptyWords;
    private static final BufferedImage NO_PICTURE = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "store-pictures"); t.setDaemon(true); return t; });

    /**
     * table: the section's list (its rows and selection); cardOf: the card for a row; act: the card's key
     * (Install or Update) on a row; menu: the right-click menu for the selection; changed: a sort or filter was changed.
     */
    Store(String kind, JTable table, IntFunction<Card> cardOf, IntConsumer act, Supplier<JPopupMenu> menu, Runnable changed) {
        super(new BorderLayout());
        this.kind = kind;
        this.table = table;
        this.cardOf = cardOf;
        this.act = act;
        this.menu = menu;
        grid = new Grid(false);
        strip = new Grid(true);
        this.changed = () -> { grid.fadeIn(); changed.run(); }; // a new sort or filter: the cards fade in
        setOpaque(false);
        chips.setOpaque(false);

        sortBox = new SortBox(kind + "StoreOrder", this.changed);
        categoryKey.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Category"));
        categoryKey.addActionListener(e -> categoryMenu());
        categoryKey.setVisible(false); // until there are categories to choose from (themes have none)
        categoryKey.setHorizontalTextPosition(SwingConstants.LEFT);
        categoryKey.setIconTextGap(12);
        Icon chevron = new Icon() { // the drop-downs' chevron
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Theme.MUTED);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[] { x + 1, x + 5, x + 9 }, new int[] { y + 3, y + 7, y + 3 }, 3);
                g2.dispose();
            }
            @Override public int getIconWidth() { return 10; }
            @Override public int getIconHeight() { return 10; }
        };
        categoryKey.setIcon(chevron);
        statusKey.setIcon(chevron);
        statusKey.setHorizontalTextPosition(SwingConstants.LEFT);
        statusKey.setIconTextGap(12);
        statusKey.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Status"));
        statusKey.addActionListener(e -> statusMenu());
        statusKey.setVisible(false);
        for (String s : new String[] { "Any status", "Not installed", "Installed", "Update available" }) statusBox.addItem(PatchbayLauncher.t(s));
        statusBox.addActionListener(e -> { if (!quiet) this.changed.run(); });
        refreshSoon.setRepeats(false);
        sortPart = part(Theme.label(PatchbayLauncher.t("Sort by"), Theme.text(13f), Theme.MUTED), sortBox);
        sortPart.setVisible(false);
        pillsRow.setBorder(new EmptyBorder(0, 2, 14, 2));
        pillsRow.add(pills);
        pillsRow.setVisible(false);
        add(pillsRow, BorderLayout.NORTH);
        JPanel content = new Content();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        content.setBorder(new EmptyBorder(2, 2, 12, 2));
        for (JComponent c : new JComponent[] { chips, chipsGap, stripHead, gap(10), strip, stripGap, gridHead, gap(10), grid, empty }) {
            c.setAlignmentX(LEFT_ALIGNMENT);
            content.add(c);
        }
        empty.setBorder(new EmptyBorder(30, 4, 0, 0));
        JScrollPane scroll = new JScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        add(scroll, BorderLayout.CENTER);
        table.getSelectionModel().addListSelectionListener(e -> {
            grid.repaint();
            strip.repaint();
            grid.getAccessibleContext().firePropertyChange(AccessibleContext.ACCESSIBLE_NAME_PROPERTY, null, grid.getAccessibleContext().getAccessibleName());
        });
        table.getModel().addTableModelListener(e -> {
            grid.anchor = strip.anchor = -1; // a Shift-click range starts at a card again, not at a row that now holds another
            SwingUtilities.invokeLater(this::refresh);
        });
        recommend(List.of());
    }

    /** "group repo" of the sources on the launcher author's list (Sources' Recommended), once it has come. */
    private static final Set<String> RECOMMENDED = ConcurrentHashMap.newKeySet();
    private static final List<Runnable> WAITING = new ArrayList<>();
    private static boolean asking, known;

    /** Fetches the author's list of sources once, in the background; then whenKnown runs on the event thread. */
    static void askRecommended(Runnable whenKnown) {
        WAITING.add(whenKnown); // run again when the fresh list comes in
        if (known) whenKnown.run();
        if (asking) return;
        asking = true;
        java.nio.file.Path kept = ListCache.file("recommended");
        try { // the list kept from the last run shows the strip at once
            for (Object o : Mods.Json.array(Mods.Json.parse(java.nio.file.Files.readString(kept)))) RECOMMENDED.add(String.valueOf(o));
            known = true;
            whenKnown.run();
        } catch (java.io.IOException | RuntimeException none) { /* none kept: the strip waits for GitHub */ }
        new Thread(() -> {
            Set<String> fresh = new HashSet<>();
            boolean got = false;
            try {
                for (Sources.Suggestion s : Sources.listed()) fresh.add(s.group() + " " + s.repo().toLowerCase(Locale.ROOT));
                got = true;
                java.nio.file.Files.createDirectories(kept.getParent());
                java.nio.file.Files.writeString(kept, Mods.Json.write(new ArrayList<>(fresh)));
            } catch (java.io.IOException | RuntimeException none) { /* no list: the kept one, or no strip */ }
            boolean replace = got;
            SwingUtilities.invokeLater(() -> {
                if (replace) { RECOMMENDED.clear(); RECOMMENDED.addAll(fresh); }
                known = true;
                new ArrayList<>(WAITING).forEach(Runnable::run);
            });
        }, "store-recommended").start();
    }

    /** True when an item's source is on the author's list of sources (Sources' Recommended): what the Recommended strip shows. */
    static boolean recommended(String group, String repo) {
        return repo != null && RECOMMENDED.contains(group + " " + repo.toLowerCase(Locale.ROOT));
    }

    /** The store (Browse) or the list (My gear) in the place Rows.listWith made. */
    void browse(boolean on) {
        if (getParent() != null && getParent().getLayout() instanceof CardLayout views) views.show(getParent(), on ? "store" : "list");
        shown = on;
        showTools();
        if (on) refresh();
    }

    /** Browse is on: only then are pictures fetched. */
    private boolean shown;

    /** The room under the chips and under the strip, hidden with them. */
    private final JComponent chipsGap = gap(14), stripGap = gap(20);

    private static JComponent gap(int h) { return (JComponent) Box.createRigidArea(new Dimension(0, h)); }

    /** Author (the toolbar's box) shows as a pill too; works: mods can say whether they run on this Bitwig (the switch shows). */
    void filters(Theme.AuthorBox author, boolean works) {
        authorBox = author;
        this.works = works;
        showTools();
    }

    /** A sort or filter of Browse's is on (not Author or Search): the Recommended strip makes way. */
    boolean filtered() { return !picked.isEmpty() || statusBox.getSelectedIndex() > 0 || worksOn && works; }

    /** The ticked categories (none: all) let this row's tag through. */
    boolean accepts(String rowTag) { return picked.isEmpty() || picked.contains(rowTag); }

    /** Status and Works on my Bitwig let this row through: state as a Card's, works whether it runs on this Bitwig. */
    boolean accepts(int state, boolean works) {
        boolean status = switch (statusBox.getSelectedIndex()) {
            case 1 -> state == INSTALL || state == NONE;
            case 2 -> state == INSTALLED || state == UPDATE;
            case 3 -> state == UPDATE;
            default -> true;
        };
        return status && (works || !worksOn || !this.works);
    }

    /** The chips over the grid: All, then these tags (in this order). Ticked tags that are gone are let go. */
    void tags(List<String> found) {
        // a ticked category that the search or the side list hides for now stays ticked: its pill takes it off
        categories = found.size() > 1;
        categoryKey.setVisible(shown && categories);
        if (found.equals(tags) && chips.getComponentCount() > 0) { showChips(); return; }
        tags = List.copyOf(found);
        chips.removeAll();
        List<String> all = new ArrayList<>();
        all.add("");
        all.addAll(tags);
        for (String t : all) {
            JButton b = Theme.button(t.isEmpty() ? PatchbayLauncher.t("All") : t, "nav");
            b.putClientProperty("tag", t);
            b.getAccessibleContext().setAccessibleDescription(PatchbayLauncher.t("Category"));
            b.addActionListener(e -> pick(t, t.isEmpty() || !picked.contains(t)));
            chips.add(b);
        }
        chips.setVisible(tags.size() > 1);
        chipsGap.setVisible(tags.size() > 1);
        showChips();
        chips.revalidate();
    }

    /** Ticks a category on or off ("" on: all of them, none ticked). */
    private void pick(String tag, boolean on) {
        if (tag.isEmpty()) picked.clear();
        else if (on) picked.add(tag);
        else picked.remove(tag);
        showChips();
        changed.run();
    }

    private void works(boolean on) {
        worksOn = on;
        if (!quiet) changed.run();
    }

    /** The section is busy (an install, the first load): the cards' keys show dimmed, as pressing them does nothing. */
    void busy(boolean on) {
        busy = on;
        grid.repaint();
        strip.repaint();
    }

    /** What the empty list says (the list is still loading, say); null: the usual words. */
    void emptyText(String words) { emptyWords = words; }

    /** The Status key's menu: one of the states, and (mods) Works on my Bitwig. */
    private void statusMenu() {
        JPopupMenu m = Theme.menu();
        for (int i = 0; i < statusBox.getItemCount(); i++) {
            int at = i;
            m.add(Theme.tick(statusBox.getItemAt(i), statusBox.getSelectedIndex() == i, on -> statusBox.setSelectedIndex(at)));
        }
        if (works) {
            m.addSeparator();
            m.add(Theme.tick(PatchbayLauncher.t("Works on my Bitwig"), worksOn, this::works));
        }
        m.show(statusKey, 0, statusKey.getHeight() + 4);
    }

    /** The Status key says what it lets through: the state, Works on my Bitwig, or both as a count. */
    private void showStatusKey() {
        boolean state = statusBox.getSelectedIndex() > 0, on = worksOn && works;
        statusKey.setText(state && on ? PatchbayLauncher.t("Status") + " \u00b7 2" : state ? (String) statusBox.getSelectedItem()
            : on ? PatchbayLauncher.t("Works on my Bitwig") : PatchbayLauncher.t("Status"));
    }

    /** The Category key's menu: a tick for each category, several at once. */
    private void categoryMenu() {
        JPopupMenu m = Theme.menu();
        for (String t : tags) m.add(Theme.tick(t, picked.contains(t), on -> pick(t, on)));
        if (!picked.isEmpty()) {
            m.addSeparator();
            m.add(Theme.item(PatchbayLauncher.t("All"), null, true, () -> pick("", true)));
        }
        m.show(categoryKey, 0, categoryKey.getHeight() + 4);
    }

    private void showChips() {
        for (Component c : chips.getComponents())
            if (c instanceof JButton b) {
                String t = (String) b.getClientProperty("tag");
                b.putClientProperty("current", t.isEmpty() ? picked.isEmpty() : picked.contains(t));
                b.repaint();
            }
        String words = picked.isEmpty() ? PatchbayLauncher.t("Category") : picked.size() == 1 ? picked.iterator().next()
            : PatchbayLauncher.t("Category") + " \u00b7 " + picked.size();
        categoryKey.setText(words);
    }

    /** The filters in force as pills that take themselves off, then Clear all; rebuilt only when they change. */
    private void showPills() {
        showStatusKey();
        // keyed by kind and words: an author named like a category still gets a pill of its own
        Map<String, Runnable> off = new LinkedHashMap<>();
        for (String t : picked) off.put("tag:" + t, () -> pick(t, false));
        if (statusBox.getSelectedIndex() > 0) off.put("status:" + statusBox.getSelectedItem(), () -> statusBox.setSelectedIndex(0));
        if (worksOn && works) off.put("works:" + PatchbayLauncher.t("Works on my Bitwig"), () -> works(false));
        if (authorBox != null && authorBox.getSelectedIndex() > 0) off.put("author:" + authorBox.getSelectedItem(), () -> authorBox.setSelectedIndex(0));
        List<String> now = List.copyOf(off.keySet());
        if (now.equals(pillsShown)) return;
        pillsShown = now;
        pills.removeAll();
        off.forEach((key, remove) -> {
            String words = key.substring(key.indexOf(':') + 1);
            JButton b = Theme.button(words + "  \u00d7", "nav");
            b.putClientProperty("current", true);
            b.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Remove filter") + " " + words);
            b.addActionListener(e -> remove.run());
            pills.add(b);
        });
        if (!off.isEmpty()) {
            JButton clear = Theme.button(PatchbayLauncher.t("Clear all"), "link");
            clear.addActionListener(e -> {
                quiet = true;
                picked.clear();
                statusBox.setSelectedIndex(0);
                worksOn = false;
                quiet = false;
                if (authorBox != null && authorBox.getSelectedIndex() > 0) authorBox.setSelectedIndex(0); // the page's own box: it refilters by itself
                showChips();
                changed.run();
            });
            pills.add(clear);
        }
        pillsRow.setVisible(!off.isEmpty());
        pills.revalidate();
        pills.repaint();
    }

    /** Lays parts side by side, centred on one line. */
    private static JPanel part(JComponent... parts) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.X_AXIS));
        p.setOpaque(false);
        for (JComponent c : parts) {
            if (p.getComponentCount() > 0) p.add(Box.createHorizontalStrut(8));
            c.setAlignmentY(CENTER_ALIGNMENT);
            p.add(c);
        }
        p.add(Box.createVerticalStrut(32)); // as tall as the boxes beside it, so the parts sit centred on one line
        return p;
    }

    /** The rows (by index in the list) for the Recommended strip; empty hides it. */
    void recommend(List<Integer> rows) {
        strip.only = rows;
        refresh();
    }

    private void refresh() {
        int n = table.getRowCount();
        boolean any = !strip.only.isEmpty() && n > 2 * strip.cols(); // a short list is all in view anyway
        stripHead.setVisible(any);
        strip.setVisible(any);
        stripGap.setVisible(any);
        gridHead.setText(PatchbayLauncher.t(n == 1 ? "1 " + kind.replaceAll("s$", "") : "{n} " + kind).replace("{n}", String.valueOf(n)));
        showPills();
        gridHead.setVisible(n > 0);
        empty.setText(emptyWords != null ? emptyWords : PatchbayLauncher.t("Nothing here. Try another category, list or search."));
        empty.setVisible(n == 0);
        for (Grid g : List.of(grid, strip)) {
            g.pictures = false;
            // shortcut: every card's picture is asked for at once (2 at a time); fine for a few hundred items
            if (shown) for (int i = 0; i < g.count(); i++) g.pictures |= picture(cardOf.apply(g.rowOf(i))) != null;
        }
        grid.again();
        strip.again();
        grid.rehover.run();
        strip.rehover.run();
        grid.revalidate();
        strip.revalidate();
        revalidate();
        repaint();
    }

    /** The card's picture when it is in hand; else null, and it is fetched once in the background. */
    private BufferedImage picture(Card c) {
        if (c.pictureKey() == null || c.picture() == null) return null;
        BufferedImage have = pictures.get(c.pictureKey());
        if (have != null) return have == NO_PICTURE ? null : have;
        Long failed = failedAt.get(c.pictureKey());
        if (failed != null && System.currentTimeMillis() - failed < 60_000) return null;
        if (asked.add(c.pictureKey())) LOADER.submit(() -> {
            BufferedImage img;
            try { img = c.picture().get(); }
            catch (RuntimeException notNow) { // the network, say: the drawn tile for now, asked again later
                failedAt.put(c.pictureKey(), System.currentTimeMillis());
                asked.remove(c.pictureKey());
                return;
            }
            pictures.put(c.pictureKey(), img == null ? NO_PICTURE : Theme.shrink(img, 640));
            SwingUtilities.invokeLater(refreshSoon::restart); // a first picture brings the picture area in
        });
        return null;
    }

    /** "Name, category, by author, 1.2k downloads, installed": what a screen reader says for a card. */
    private String spoken(int row) {
        if (row < 0 || row >= table.getRowCount()) return PatchbayLauncher.t("Nothing selected");
        Card c = cardOf.apply(row);
        List<String> parts = new ArrayList<>(List.of(c.name()));
        if (!c.tag().isEmpty()) parts.add(c.tag());
        if (!c.by().isEmpty()) parts.add(c.by());
        if (c.downloads() >= 0) parts.add(PatchbayLauncher.t("{n} downloads").replace("{n}", String.valueOf(c.downloads())));
        String key = keyWord(c.state());
        if (!key.isEmpty()) parts.add(key);
        return String.join(", ", parts);
    }

    private static String keyWord(int state) {
        return switch (state) {
            case INSTALL -> PatchbayLauncher.t("Install");
            case UPDATE -> PatchbayLauncher.t("Update");
            case INSTALLED -> PatchbayLauncher.t("Installed");
            default -> "";
        };
    }

    /** As wide as the scroll pane, so the grid wraps its cards instead of scrolling sideways. */
    private static final class Content extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(24, r.height - 48); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
        @Override public void setBounds(int x, int y, int w, int h) {
            boolean wider = w != getWidth();
            super.setBounds(x, y, w, h);
            if (wider) SwingUtilities.invokeLater(this::revalidate);
        }
    }

    /** A see-through panel whose size is worked out each time it is asked (never a cached one): its lines wrap to the width it is in now. */
    private static final class Lines extends JPanel {
        Lines(LayoutManager layout) { super(layout); setOpaque(false); }
        @Override public Dimension getPreferredSize() { return getLayout().preferredLayoutSize(this); }
    }

    /** The chips in lines, as many on each as fit. */
    private static final class Wrap implements LayoutManager {
        private static final int H = 6, V = 6;
        @Override public void addLayoutComponent(String name, Component c) { }
        @Override public void removeLayoutComponent(Component c) { }
        @Override public Dimension minimumLayoutSize(Container p) { return new Dimension(0, 0); }
        @Override public Dimension preferredLayoutSize(Container p) { return new Dimension(1, place(p, false)); }
        @Override public void layoutContainer(Container p) { place(p, true); }
        /** The component whose width the lines fit (null: the parent): the bar over the scroll pane is laid out before it has its own. */
        private final Component measure;
        Wrap(Component measure) { this(measure, 0); }
        /** give: how much narrower than it would like the first part may get to keep the rest on its line. */
        private final int give;
        Wrap(Component measure, int give) { this.measure = measure; this.give = give; }
        private int place(Container p, boolean move) {
            Component m = measure != null ? measure : p.getParent();
            int width = m != null && m.getWidth() > 0 ? m.getWidth() - 4 : 600, x = 0, y = 0, line = 0, rest = 0;
            Component first = null;
            for (Component c : p.getComponents())
                if (c.isVisible()) { if (first == null) first = c; else rest += H + c.getPreferredSize().width; }
            for (Component c : p.getComponents()) {
                if (!c.isVisible()) continue;
                Dimension d = c.getPreferredSize();
                int w = Math.min(d.width, width); // a part wider than the row (the toolbar) gives way, its search field shrinks
                if (c == first && w + rest > width && Math.max(d.width - give, c.getMinimumSize().width) + rest <= width) w = width - rest; // so the rest fits on its line
                if (x > 0 && x + w > width) { x = 0; y += line + V; line = 0; }
                if (move) c.setBounds(x, y, w, d.height);
                x += w + H;
                line = Math.max(line, d.height);
            }
            return y + line;
        }
    }

    /** The cards, painted: all the list's rows, or (strip) the recommended ones in one line. */
    private final class Grid extends JComponent {
        private final boolean stripOnly;
        List<Integer> only = List.of();
        boolean pictures;
        private int hover = -1, anchor = -1;
        private int left = -1; // the card the pointer just left, fading back
        private double hoverIn = 1, shown = 1;
        private javax.swing.Timer hovering, fading;
        private Runnable rehover; // the hover worked out again where the pointer is (the cards moved under it)

        /** The pointer is over card i now (-1: none): its lift fades in while the last one's fades out. */
        private void hover(int i) {
            left = hover;
            hover = i;
            hoverIn = 0;
            hovering = Theme.animate(hovering, 140, p -> { hoverIn = p; repaintCard(left); repaintCard(hover); });
        }

        private void repaintCard(int i) { if (i >= 0 && i < count()) repaint(bounds(i)); }

        /** The cards fade in (a new sort or filter). */
        void fadeIn() {
            shown = 0.15;
            fading = Theme.animate(fading, 180, p -> { shown = 0.15 + 0.85 * p; repaint(); });
        }

        Grid(boolean stripOnly) {
            this.stripOnly = stripOnly;
            setFocusable(true);
            setOpaque(false);
            setToolTipText("");
            ToolTipManager.sharedInstance().registerComponent(this);
            java.awt.event.MouseAdapter mouse = new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    int i = at(e.getPoint());
                    if (i < 0) return;
                    int row = rowOf(i);
                    if (e.isPopupTrigger()) { popup(e, row); return; }
                    if (!SwingUtilities.isLeftMouseButton(e)) return;
                    if (onKey(i, e.getPoint())) { select(i, false, false); act.accept(row); return; }
                    select(i, e.isShiftDown(), (e.getModifiersEx() & Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()) != 0);
                }
                @Override public void mouseReleased(MouseEvent e) { int i = at(e.getPoint()); if (i >= 0 && e.isPopupTrigger()) popup(e, rowOf(i)); }
                @Override public void mouseMoved(MouseEvent e) {
                    int i = at(e.getPoint());
                    setCursor(Cursor.getPredefinedCursor(i >= 0 && onKey(i, e.getPoint()) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                    if (i != hover) hover(i);
                }
                @Override public void mouseExited(MouseEvent e) { if (hover != -1) hover(-1); }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            rehover = Theme.rehover(this, mouse);
            addFocusListener(new java.awt.event.FocusAdapter() {
                @Override public void focusGained(java.awt.event.FocusEvent e) { repaint(); }
                @Override public void focusLost(java.awt.event.FocusEvent e) { repaint(); }
            });
            key(KeyEvent.VK_LEFT, 0, () -> move(-1, false));
            key(KeyEvent.VK_RIGHT, 0, () -> move(1, false));
            key(KeyEvent.VK_UP, 0, () -> move(-cols(), false));
            key(KeyEvent.VK_DOWN, 0, () -> move(cols(), false));
            key(KeyEvent.VK_LEFT, KeyEvent.SHIFT_DOWN_MASK, () -> move(-1, true));
            key(KeyEvent.VK_RIGHT, KeyEvent.SHIFT_DOWN_MASK, () -> move(1, true));
            key(KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK, () -> move(-cols(), true));
            key(KeyEvent.VK_DOWN, KeyEvent.SHIFT_DOWN_MASK, () -> move(cols(), true));
            key(KeyEvent.VK_HOME, 0, () -> { if (count() > 0) select(0, false, false); });
            key(KeyEvent.VK_END, 0, () -> { if (count() > 0) select(count() - 1, false, false); });
            key(KeyEvent.VK_ENTER, 0, () -> { int i = lead(); if (i >= 0 && keyOf(cardOf.apply(rowOf(i))) != null) act.accept(rowOf(i)); });
            key(KeyEvent.VK_A, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx(), () -> { if (!stripOnly) table.selectAll(); });
            key(KeyEvent.VK_ESCAPE, 0, table::clearSelection);
            key(KeyEvent.VK_CONTEXT_MENU, 0, () -> { int i = lead(); if (i >= 0) { Rectangle r = bounds(i); popupAt(r.x + 20, r.y + 20); } });
        }

        private void key(int code, int mods, Runnable action) {
            String name = "store-" + code + "-" + mods;
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, mods), name);
            getActionMap().put(name, new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) { action.run(); }
            });
        }

        int count() { return stripOnly ? Math.min(valid().size(), cols()) : table.getRowCount(); }

        // the strip's rows from the last Browse list: the list may have changed since (My gear, a filter), so skip gone rows
        private List<Integer> valid() { return only.stream().filter(r -> r < table.getRowCount()).toList(); }

        int rowOf(int i) { return stripOnly ? valid().get(i) : i; }

        /** The card (index here) of the list's lead row, or of the first selected one shown here; -1 for none. */
        int lead() {
            int lead = table.getSelectionModel().getLeadSelectionIndex();
            for (int i = 0; i < count(); i++) if (rowOf(i) == lead && table.isRowSelected(lead)) return i;
            for (int i = 0; i < count(); i++) if (table.isRowSelected(rowOf(i))) return i;
            return -1;
        }

        int cols() { return columns(width()); }

        private int width() {
            Container p = getParent();
            int w = p == null ? 0 : p.getWidth() - p.getInsets().left - p.getInsets().right;
            return w > 0 ? w : Math.max(getWidth(), MIN_W);
        }

        int cardW() { int c = cols(); return (width() - (c - 1) * GAP) / c; }
        /** The picture area's height: none unless a card here has a picture (themes' screenshots, devices' panels). */
        int pictureH() { return pictures ? Math.max(96, Math.min(170, cardW() * 9 / 20)) : 0; }
        /** Where each line of cards starts (one more entry: the end), for the width and cards it was worked out for. */
        private int[] tops = new int[] { 0 };
        private int topsW = -1, topsN = -1;

        /** Room for the name beside the badge. */
        int titleRoom() { return cardW() - 28 - BADGE - 10; }

        String about(Card c) { return aboutShown(c.about(), c.notes(), c.name(), getFontMetrics(Theme.medium(15f)).stringWidth(c.name()) > titleRoom(), c.made()); }

        /** Each line as high as its tallest card: one with a description has room for it, a line without none. */
        private int[] tops() {
            int n = count(), c = cols();
            if (topsW == width() && topsN == n) return tops;
            int lines = (n + c - 1) / c, y = 0;
            int[] out = new int[lines + 1];
            for (int l = 0; l < lines; l++) {
                out[l] = y;
                boolean about = false;
                for (int i = l * c; i < Math.min(n, l * c + c) && !about; i++) about = !about(cardOf.apply(rowOf(i))).isEmpty();
                y += pictureH() + TEXT_H + (about ? ABOUT_H : 0) + GAP;
            }
            out[lines] = Math.max(0, y - GAP);
            tops = out;
            topsW = width();
            topsN = n;
            return out;
        }

        /** Work the lines out again (the cards changed). */
        void again() { topsN = -1; }

        Rectangle bounds(int i) {
            int c = cols(), w = cardW(), l = i / c;
            int[] t = tops();
            if (l + 1 >= t.length) return new Rectangle();
            return new Rectangle((i % c) * (w + GAP), t[l], w, t[l + 1] - t[l] - (l + 2 < t.length ? GAP : 0));
        }

        int at(Point p) {
            for (int i = 0; i < count(); i++) if (bounds(i).contains(p)) return i;
            return -1;
        }

        @Override public Dimension getPreferredSize() {
            int[] t = tops();
            return new Dimension(width(), t[t.length - 1]);
        }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        private void select(int i, boolean extend, boolean toggle) {
            int row = rowOf(i);
            ListSelectionModel s = table.getSelectionModel();
            if (extend && anchor >= 0 && !stripOnly) s.setSelectionInterval(Math.min(anchor, row), Math.max(anchor, row));
            else if (toggle) { if (table.isRowSelected(row)) s.removeSelectionInterval(row, row); else s.addSelectionInterval(row, row); anchor = row; }
            else { s.setSelectionInterval(row, row); anchor = row; }
            scrollRectToVisible(bounds(i));
        }

        private void move(int by, boolean extend) {
            int n = count();
            if (n == 0) return;
            int i = lead();
            int to = i < 0 ? 0 : Math.max(0, Math.min(n - 1, i + by));
            if (extend && anchor < 0 && i >= 0) anchor = rowOf(i);
            select(to, extend, false);
        }

        private void popup(MouseEvent e, int row) { if (!table.isRowSelected(row)) table.setRowSelectionInterval(row, row); popupAt(e.getX(), e.getY()); }

        private void popupAt(int x, int y) {
            JPopupMenu m = menu.get();
            if (m.getComponentCount() > 0) m.show(this, x, y);
        }

        /** The key's word for a card, or null when it has no key to press. */
        private String keyOf(Card c) {
            return c.state() == INSTALL ? PatchbayLauncher.t("Install") : c.state() == UPDATE ? PatchbayLauncher.t("Update") : null;
        }

        private Rectangle keyBounds(int i, Card c) {
            String word = keyOf(c);
            if (word == null) return null;
            Rectangle b = bounds(i);
            int w = getFontMetrics(Theme.medium(12f)).stringWidth(word) + 28;
            return new Rectangle(b.x + b.width - 12 - w, b.y + b.height - 12 - KEY_H, w, KEY_H);
        }

        private boolean onKey(int i, Point p) {
            Rectangle k = keyBounds(i, cardOf.apply(rowOf(i)));
            return k != null && k.contains(p);
        }

        @Override public String getToolTipText(MouseEvent e) {
            int i = at(e.getPoint());
            if (i < 0) return null;
            Card c = cardOf.apply(rowOf(i));
            if (onKey(i, e.getPoint())) return keyOf(c);
            String about = "<br>" + esc(about(c));
            String dl = c.downloads() >= 0 ? "<br>" + PatchbayLauncher.t("{n} downloads").replace("{n}", String.valueOf(c.downloads())) : "";
            String when = ago(c.updated(), java.time.Instant.now()).isEmpty() ? "" : "<br>" + PatchbayLauncher.t("Released") + " " + esc(c.updated().substring(0, Math.min(10, c.updated().length())));
            return "<html><body style='width:280px'><b>" + esc(c.name()) + "</b>" + about + dl + when + "</body></html>";
        }

        private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

        @Override public AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {
                @Override public AccessibleRole getAccessibleRole() { return AccessibleRole.LIST; }
                @Override public String getAccessibleName() {
                    int i = lead();
                    return (stripOnly ? PatchbayLauncher.t("Recommended") + ": " : "") + (i < 0 ? PatchbayLauncher.t("Nothing selected") : spoken(rowOf(i)));
                }
            };
            return accessibleContext;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (shown < 1) g2.setComposite(AlphaComposite.SrcOver.derive((float) shown));
            Rectangle clip = g.getClipBounds();
            int lead = isFocusOwner() ? lead() : -1;
            for (int i = 0; i < count(); i++) {
                Rectangle b = bounds(i);
                if (clip != null && !clip.intersects(b)) continue;
                paintCard(g2, i, b, cardOf.apply(rowOf(i)), table.isRowSelected(rowOf(i)), i == lead);
            }
            g2.dispose();
        }

        private void paintCard(Graphics2D g, int i, Rectangle b, Card c, boolean selected, boolean focused) {
            int arc = 12, ph = pictureH();
            Shape card = new java.awt.geom.RoundRectangle2D.Float(b.x, b.y, b.width, b.height, arc, arc);
            double lift = i == hover ? hoverIn : i == left ? 1 - hoverIn : 0;
            g.setColor(selected ? Theme.ACCENT_SEL : Theme.blend(Theme.FRAME, Theme.CONTROL, lift));
            g.fill(card);
            if (lift > 0 && !selected) { // under the pointer the card lifts: its edge lights up
                g.setColor(tint(Theme.LINE, (int) (255 * lift)));
                g.draw(new java.awt.geom.RoundRectangle2D.Float(b.x + 0.5f, b.y + 0.5f, b.width - 1, b.height - 1, arc, arc));
            }
            Color tc = c.tagColour() == null ? Theme.ACCENT : c.tagColour();
            if (ph > 0) {
                // the picture over the card's top; a card here without one gets a quiet well with its icon
                Graphics2D p = (Graphics2D) g.create();
                p.clip(card);
                p.clipRect(b.x, b.y, b.width, ph);
                p.setColor(Theme.WELL);
                p.fillRect(b.x, b.y, b.width, ph);
                BufferedImage img = picture(c);
                if (img != null) {
                    double area = (double) b.width / ph, own = (double) img.getWidth() / img.getHeight();
                    boolean cover = Math.abs(Math.log(own / area)) < 0.45; // near the same shape: fill; a tall or very wide one: whole
                    double s = cover ? Math.max((double) b.width / img.getWidth(), (double) ph / img.getHeight()) : Math.min((double) b.width / img.getWidth(), (double) ph / img.getHeight());
                    int w = (int) (img.getWidth() * s), h = (int) (img.getHeight() * s);
                    p.drawImage(img, b.x + (b.width - w) / 2, b.y + (ph - h) / 2, w, h, null);
                } else if (c.glyph() != null) Categories.icon(c.glyph(), tint(tc, 140), 32).paintIcon(this, p, b.x + (b.width - 32) / 2, b.y + (ph - 32) / 2);
                p.dispose();
            }
            int x = b.x + 14, room = b.width - 28, y = b.y + ph + 14;
            // the badge: the category's icon (or initials) in its colour on a tint of it
            g.setColor(tint(tc, Theme.light() ? 34 : 46));
            g.fillRoundRect(x, y, BADGE, BADGE, 10, 10);
            if (c.glyph() != null) Categories.icon(c.glyph(), tc, 20).paintIcon(this, g, x + (BADGE - 20) / 2, y + (BADGE - 20) / 2);
            else {
                String initials = initials(c.tag().isEmpty() ? c.name() : c.tag());
                g.setFont(Theme.bold(14f));
                FontMetrics fm = g.getFontMetrics();
                g.setColor(tc);
                g.drawString(initials, x + (BADGE - fm.stringWidth(initials)) / 2, y + (BADGE + fm.getAscent() - fm.getDescent()) / 2);
            }
            int tx = x + BADGE + 10, troom = room - BADGE - 10;
            g.setFont(Theme.medium(15f));
            g.setColor(Theme.STRONG);
            g.drawString(fit(c.name(), g.getFontMetrics(), troom), tx, y + 15);
            g.setFont(Theme.text(12f));
            FontMetrics sm = g.getFontMetrics();
            g.setColor(Theme.MUTED);
            if (!c.by().isEmpty()) g.drawString(fit(c.by(), sm, troom), tx, y + 33);
            y += BADGE + 10;
            // the category tag
            if (!c.tag().isEmpty()) {
                g.setFont(Theme.text(11f));
                FontMetrics tm = g.getFontMetrics();
                String t = fit(c.tag(), tm, room - 16);
                g.setColor(tint(tc, Theme.light() ? 30 : 44));
                g.fillRoundRect(x, y, tm.stringWidth(t) + 16, 18, 18, 18);
                g.setColor(tc);
                g.drawString(t, x + 8, y + (18 + tm.getAscent() - tm.getDescent()) / 2);
            }
            y += c.tag().isEmpty() ? 16 : 18 + 20;
            g.setFont(Theme.text(12f));
            g.setColor(Theme.SOFT);
            for (String line : wrap(about(c), sm, room, 2)) { g.drawString(line, x, y); y += 16; }
            // the bottom line: downloads, and the key or Installed
            int keyY = b.y + b.height - 12 - KEY_H, mid = keyY + (KEY_H + sm.getAscent() - sm.getDescent()) / 2;
            String dl = shortCount(c.downloads()), when = ago(c.updated(), java.time.Instant.now());
            Rectangle kb = keyBounds(i, c);
            int footEnd = kb != null ? kb.x - 8 : b.x + b.width - 14 - 110; // "Installed" and its check
            g.setColor(Theme.MUTED);
            int fx = x;
            if (!dl.isEmpty()) {
                int cy = keyY + KEY_H / 2;
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(x + 5, cy - 6, x + 5, cy + 2); // an arrow down onto a line
                g.drawLine(x + 1, cy - 2, x + 5, cy + 2);
                g.drawLine(x + 9, cy - 2, x + 5, cy + 2);
                g.drawLine(x + 1, cy + 6, x + 9, cy + 6);
                g.drawString(dl, x + 16, mid);
                fx = x + 16 + sm.stringWidth(dl);
            }
            if (!when.isEmpty()) {
                String shown = (fx > x ? "  ·  " : "") + when;
                if (fx + sm.stringWidth(shown) <= footEnd) g.drawString(shown, fx, mid);
            }
            Rectangle k = keyBounds(i, c);
            if (k != null) {
                boolean update = c.state() == UPDATE;
                int karc = KEY_H;
                g.setColor(update && !busy ? Theme.ACCENT : selected || busy ? Theme.CONTROL : Theme.CONTROL_HOVER);
                g.fillRoundRect(k.x, k.y, k.width, k.height, karc, karc);
                g.setFont(Theme.medium(12f));
                FontMetrics km = g.getFontMetrics();
                g.setColor(busy ? Theme.DIM : update ? Theme.ACCENT_INK : Theme.TEXT);
                String word = keyOf(c);
                g.drawString(word, k.x + (k.width - km.stringWidth(word)) / 2, k.y + (KEY_H + km.getAscent() - km.getDescent()) / 2);
            } else if (c.state() == INSTALLED) {
                g.setFont(Theme.medium(12f));
                String word = PatchbayLauncher.t("Installed");
                int wx = b.x + b.width - 14 - g.getFontMetrics().stringWidth(word);
                g.setColor(Theme.SOFT);
                g.drawString(word, wx, mid);
                // the check drawn, as the font has no ✓
                int cy = keyY + KEY_H / 2;
                g.setColor(Theme.ACCENT);
                g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawPolyline(new int[] { wx - 16, wx - 12, wx - 5 }, new int[] { cy, cy + 4, cy - 4 }, 3);
            }
            if (selected || focused) {
                g.setColor(Theme.ACCENT);
                g.setStroke(new BasicStroke(focused ? 2.5f : 1.5f));
                g.draw(new java.awt.geom.RoundRectangle2D.Float(b.x + 0.75f, b.y + 0.75f, b.width - 1.5f, b.height - 1.5f, arc, arc));
            }
        }

        private static Color tint(Color c, int alpha) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha); }
    }

    /** "Piano Roll" → "PR", "mixer" → "M". */
    static String initials(String words) {
        StringBuilder b = new StringBuilder();
        for (String w : words.strip().split("[\\s_\\-]+"))
            if (!w.isEmpty() && b.length() < 2) b.append(Character.toUpperCase(w.charAt(0)));
        return b.toString();
    }

    private static String fit(String s, FontMetrics fm, int room) {
        if (fm.stringWidth(s) <= room) return s;
        int end = s.length();
        while (end > 1 && fm.stringWidth(s.substring(0, end).stripTrailing() + "…") > room) end--;
        return s.substring(0, end).stripTrailing() + "…";
    }

    /** Up to max lines of the text broken at spaces; the last one cut with … when the text goes on. */
    private static List<String> wrap(String text, FontMetrics fm, int room, int max) {
        List<String> out = new ArrayList<>();
        String[] words = text.strip().split("\\s+");
        StringBuilder line = new StringBuilder();
        int i = 0;
        for (; i < words.length && out.size() < max; i++) {
            String next = line.length() == 0 ? words[i] : line + " " + words[i];
            if (fm.stringWidth(next) <= room || line.length() == 0) { line = new StringBuilder(next); continue; }
            out.add(line.toString());
            line = new StringBuilder(words[i]);
        }
        if (out.size() < max && line.length() > 0) { out.add(line.toString()); line.setLength(0); }
        if (out.isEmpty()) return out;
        boolean more = i < words.length || line.length() > 0;
        String last = out.get(out.size() - 1);
        out.set(out.size() - 1, more ? fit(last + " …", fm, room).replace(" …", "…") : fit(last, fm, room));
        return out;
    }
}
