import java.awt.Color;
import java.lang.invoke.MethodHandle;
import java.util.Locale;
import java.util.Optional;
import javax.swing.JFrame;

/**
 * Windows draws the window's title bar and frame itself, light by default, so a dark launcher sat in a white frame
 * (issue #8). This asks Windows for a title bar in the launcher's own colours: dark mode on Windows 10 and 11, and on
 * Windows 11 also the exact colour of the top bar, its text and the frame line.
 *
 * It calls Windows (user32, dwmapi) through Java's foreign function API, which is final from Java 22 (Bitwig 6 brings
 * Java 25). The API is reached by reflection, since the launcher is built for Java 21. Anything missing or refused
 * (older Java, older Windows) leaves the usual title bar: nothing breaks.
 */
final class WindowsTitleBar {
    private WindowsTitleBar() { }

    private static final int DARK_MODE = 20, DARK_MODE_BEFORE_20H1 = 19, BORDER_COLOR = 34, CAPTION_COLOR = 35, TEXT_COLOR = 36;
    private static final int SWP_FRAMECHANGED = 0x0020, SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004;

    /** Gives the frame's title bar the launcher's look; call once the window is shown. Only on Windows. */
    static void paint(JFrame frame, boolean dark, Color caption, Color text, Color border) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return;
        try {
            Native n = new Native();
            Object title = n.wide(frame.getTitle()), awtClass = n.wide("SunAwtFrame");
            Object hwnd = n.call("user32", "FindWindowW", true, new Class<?>[] { n.address, n.address }, awtClass, title);
            if (n.isNull(hwnd)) return;
            int failed = n.set(hwnd, DARK_MODE, dark ? 1 : 0);
            if (failed != 0) n.set(hwnd, DARK_MODE_BEFORE_20H1, dark ? 1 : 0);
            n.set(hwnd, CAPTION_COLOR, colorRef(caption)); // Windows 11; Windows 10 says no and keeps dark mode
            n.set(hwnd, TEXT_COLOR, colorRef(text));
            n.set(hwnd, BORDER_COLOR, colorRef(border));
            // redraws the frame now, so the title bar doesn't wait for the next time the window loses focus
            n.call("user32", "SetWindowPos", false,
                new Class<?>[] { n.address, n.address, int.class, int.class, int.class, int.class, int.class },
                hwnd, n.nullAddress(), 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER);
        } catch (Throwable notThisTime) {
            // older Java or Windows: the usual title bar stays
        }
    }

    /** Windows colours are 0x00BBGGRR. */
    private static int colorRef(Color c) { return c.getRed() | c.getGreen() << 8 | c.getBlue() << 16; }

    /** The few calls of java.lang.foreign this needs, by reflection. */
    private static final class Native {
        final Class<?> address = Class.forName("java.lang.foreign.MemorySegment");
        private final Class<?> layoutClass = Class.forName("java.lang.foreign.MemoryLayout");
        private final Class<?> valueLayout = Class.forName("java.lang.foreign.ValueLayout");
        private final Class<?> arenaClass = Class.forName("java.lang.foreign.Arena");
        private final Class<?> lookupClass = Class.forName("java.lang.foreign.SymbolLookup");
        private final Class<?> linkerClass = Class.forName("java.lang.foreign.Linker");
        private final Class<?> descriptorClass = Class.forName("java.lang.foreign.FunctionDescriptor");
        private final Object arena = arenaClass.getMethod("ofAuto").invoke(null);
        private final Object linker = linkerClass.getMethod("nativeLinker").invoke(null);
        private final Object addressLayout = valueLayout.getField("ADDRESS").get(null);
        private final Object intLayout = valueLayout.getField("JAVA_INT").get(null);
        private final Object charLayout = valueLayout.getField("JAVA_CHAR").get(null);

        Native() throws ReflectiveOperationException { }

        /** A Windows wide string (UTF-16, ending in 0) in native memory. */
        Object wide(String s) throws ReflectiveOperationException {
            Object segment = allocate(2L * (s.length() + 1));
            var setChar = address.getMethod("set", Class.forName("java.lang.foreign.ValueLayout$OfChar"), long.class, char.class);
            for (int i = 0; i < s.length(); i++) setChar.invoke(segment, charLayout, 2L * i, s.charAt(i));
            setChar.invoke(segment, charLayout, 2L * s.length(), '\0');
            return segment;
        }

        Object nullAddress() throws ReflectiveOperationException { return address.getField("NULL").get(null); }

        boolean isNull(Object segment) throws ReflectiveOperationException {
            return (long) address.getMethod("address").invoke(segment) == 0L;
        }

        /** DwmSetWindowAttribute with a 4-byte value; 0 when Windows took it. */
        int set(Object hwnd, int attribute, int value) throws Throwable {
            Object v = allocate(4);
            address.getMethod("set", Class.forName("java.lang.foreign.ValueLayout$OfInt"), long.class, int.class).invoke(v, intLayout, 0L, value);
            return (int) call("dwmapi", "DwmSetWindowAttribute", false,
                new Class<?>[] { address, int.class, address, int.class }, hwnd, attribute, v, 4);
        }

        /** Calls a function of a Windows library: returns an address (returnsAddress) or an int. */
        Object call(String library, String function, boolean returnsAddress, Class<?>[] types, Object... args) throws Throwable {
            Object lookup = lookupClass.getMethod("libraryLookup", String.class, arenaClass).invoke(null, library, arena);
            Optional<?> symbol = (Optional<?>) lookupClass.getMethod("find", String.class).invoke(lookup, function);
            if (symbol.isEmpty()) throw new IllegalStateException(function);
            Object[] layouts = new Object[types.length];
            for (int i = 0; i < types.length; i++) layouts[i] = types[i] == int.class ? intLayout : addressLayout;
            Object layoutArray = java.lang.reflect.Array.newInstance(layoutClass, layouts.length);
            for (int i = 0; i < layouts.length; i++) java.lang.reflect.Array.set(layoutArray, i, layouts[i]);
            Object descriptor = descriptorClass.getMethod("of", layoutClass, layoutArray.getClass())
                .invoke(null, returnsAddress ? addressLayout : intLayout, layoutArray);
            Object options = java.lang.reflect.Array.newInstance(Class.forName("java.lang.foreign.Linker$Option"), 0);
            MethodHandle handle = (MethodHandle) linkerClass.getMethod("downcallHandle", address, descriptorClass, options.getClass())
                .invoke(linker, symbol.get(), descriptor, options);
            return handle.invokeWithArguments(args);
        }

        private Object allocate(long bytes) throws ReflectiveOperationException {
            return Class.forName("java.lang.foreign.SegmentAllocator").getMethod("allocate", long.class).invoke(arena, bytes);
        }
    }
}
