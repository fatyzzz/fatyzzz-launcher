import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The last list each section got from its sources (mods, devices, themes), kept on disk so the section shows it at once
 * on the next start and asks GitHub behind it. A list kept for other sources than the enabled ones is not used.
 */
final class ListCache {
    private ListCache() { }

    /** A kept list: its items, what else the section keeps with it, and when it was got (epoch ms). */
    record Kept<T>(List<T> items, Map<String, Object> extra, long saved) { }

    static Path file(String kind) { return PatchbayLauncher.data().resolve("cache").resolve("lists").resolve(kind + ".json"); }

    /** The enabled sources of a group, as kept with its list. */
    static List<Object> sources(String group) {
        List<Object> out = new ArrayList<>();
        for (Sources.Source s : Sources.enabled(group)) out.add(s.repo() + " " + s.filter());
        return out;
    }

    /** Keeps a list got from the group's enabled sources; extra holds maps, lists and strings. */
    static void save(String kind, String group, List<? extends Record> items, Map<String, Object> extra) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("saved", (double) System.currentTimeMillis());
        root.put("sources", sources(group));
        List<Object> encoded = new ArrayList<>();
        for (Record r : items) encoded.add(encode(r));
        root.put("items", encoded);
        root.put("extra", extra);
        write(kind, root);
    }

    private static void write(String kind, Map<String, Object> root) {
        Path f = file(kind);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(kind + ".json.tmp");
            Files.writeString(tmp, Mods.Json.write(root));
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) { } // only a cache: the list is fetched again next time
    }

    /** The kept list, or null when there is none, it can't be read, or the enabled sources changed since. */
    static <T extends Record> Kept<T> read(String kind, String group, Class<T> type) {
        try {
            Map<String, Object> root = Mods.Json.object(Mods.Json.parse(Files.readString(file(kind))));
            if (!sources(group).equals(root.get("sources"))) return null;
            List<T> items = new ArrayList<>();
            for (Object o : Mods.Json.array(root.get("items"))) items.add(type.cast(decode(o, type)));
            Map<String, Object> extra = root.get("extra") instanceof Map ? Mods.Json.object(root.get("extra")) : Map.of();
            return new Kept<>(items, extra, ((Number) root.get("saved")).longValue());
        } catch (IOException | RuntimeException | ReflectiveOperationException none) {
            return null;
        }
    }

    /** Keeps records by key (what each repository's card shows), each with its own time inside; nothing ties them to the sources. */
    static void saveMap(String kind, Map<String, ? extends Record> items) {
        Map<String, Object> root = new LinkedHashMap<>();
        items.forEach((k, r) -> root.put(k, encode(r)));
        write(kind, root);
    }

    /** The records kept by saveMap; empty when there are none or they can't be read. */
    static <T extends Record> Map<String, T> readMap(String kind, Class<T> type) {
        Map<String, T> out = new java.util.HashMap<>();
        try {
            for (Map.Entry<String, Object> e : Mods.Json.object(Mods.Json.parse(Files.readString(file(kind)))).entrySet())
                out.put(e.getKey(), type.cast(decode(e.getValue(), type)));
        } catch (IOException | RuntimeException | ReflectiveOperationException none) {
            out.clear(); // only a cache: asked again
        }
        return out;
    }

    /** A map of texts kept in extra (empty when absent). */
    static Map<String, String> texts(Object o) {
        Map<String, String> out = new java.util.HashMap<>();
        if (o instanceof Map<?, ?> m) m.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        return out;
    }

    /** A list of texts kept in extra, as a set (empty when absent). */
    static java.util.Set<String> set(Object o) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Object v : Mods.Json.array(o)) out.add(String.valueOf(v));
        return out;
    }

    private static Object encode(Object v) {
        if (v instanceof Record r) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (RecordComponent c : r.getClass().getRecordComponents()) {
                try {
                    c.getAccessor().setAccessible(true);
                    m.put(c.getName(), encode(c.getAccessor().invoke(r)));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            return m;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l) out.add(encode(o));
            return out;
        }
        if (v instanceof Number n) return n.doubleValue();
        return v; // strings, booleans and null as they are
    }

    private static Object decode(Object v, Type type) throws ReflectiveOperationException {
        if (type instanceof ParameterizedType p && p.getRawType() == List.class) {
            List<Object> out = new ArrayList<>();
            for (Object o : Mods.Json.array(v)) out.add(decode(o, p.getActualTypeArguments()[0]));
            return List.copyOf(out);
        }
        Class<?> c = (Class<?>) type;
        if (v == null && !c.isPrimitive()) return null;
        if (c.isRecord()) {
            Map<String, Object> m = Mods.Json.object(v);
            RecordComponent[] parts = c.getRecordComponents();
            Object[] args = new Object[parts.length];
            Class<?>[] types = new Class<?>[parts.length];
            for (int i = 0; i < parts.length; i++) {
                types[i] = parts[i].getType();
                args[i] = decode(m.get(parts[i].getName()), parts[i].getGenericType());
            }
            var make = c.getDeclaredConstructor(types);
            make.setAccessible(true);
            return make.newInstance(args);
        }
        if (c == long.class || c == Long.class) return ((Number) v).longValue();
        if (c == int.class || c == Integer.class) return ((Number) v).intValue();
        if (c == double.class || c == Double.class) return ((Number) v).doubleValue();
        if (c == boolean.class || c == Boolean.class) return (Boolean) v;
        return c.cast(v);
    }

    /** The quiet line under a kept list GitHub couldn't refresh. */
    static String offlineNote(long saved) {
        ZoneId zone = ZoneId.systemDefault();
        Instant at = Instant.ofEpochMilli(saved);
        String time = DateTimeFormatter.ofPattern(at.atZone(zone).toLocalDate().equals(LocalDate.now(zone)) ? "HH:mm" : "d MMM, HH:mm", java.util.Locale.forLanguageTag(I18n.lang()))
            .format(at.atZone(zone));
        return PatchbayLauncher.t("Offline: showing the list from {time}").replace("{time}", time);
    }

    /** True when the last answer said GitHub can't be asked now: a list got then came from older kept answers. */
    static boolean cutOff() {
        return Connection.state() == Connection.State.OFFLINE || Connection.state() == Connection.State.LIMIT;
    }

    /** With -Dlauncher.timing: how long after the start a list was first shown (for measuring). */
    static void timing(String what, int n) {
        if (System.getProperty("launcher.timing") == null) return;
        long start = ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(System.currentTimeMillis());
        System.err.println("timing: " + what + " (" + n + ") shown " + (System.currentTimeMillis() - start) + " ms after start");
    }
}
