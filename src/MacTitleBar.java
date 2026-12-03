import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Makes a Mac window's title bar as tall as a unified toolbar (52 pt), with the three window buttons centred in it,
 * the way native Mac apps look. Java can't move those buttons, but an empty NSToolbar in the unified style does it;
 * this hangs one on through the Objective-C runtime (Java's foreign function API, no native code shipped).
 * Used with apple.awt.fullWindowContent and transparentTitleBar, so the launcher's own top bar fills that height.
 */
final class MacTitleBar {
    private MacTitleBar() { }

    private static final Linker LINKER = Linker.nativeLinker();
    private static final ValueLayout.OfLong ID = ValueLayout.JAVA_LONG;
    private static final long UNIFIED = 3; // NSWindowToolbarStyleUnified
    private static MethodHandle getClass, selector, send, sendLong;
    private static volatile long window;

    /** Puts an empty unified toolbar on the window titled title; false when it can't (not a Mac, or the runtime refused). */
    static boolean apply(String title) {
        try {
            SymbolLookup objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global());
            MemorySegment msgSend = objc.find("objc_msgSend").orElseThrow();
            getClass = LINKER.downcallHandle(objc.find("objc_getClass").orElseThrow(), FunctionDescriptor.of(ID, ValueLayout.ADDRESS));
            selector = LINKER.downcallHandle(objc.find("sel_registerName").orElseThrow(), FunctionDescriptor.of(ID, ValueLayout.ADDRESS));
            send = LINKER.downcallHandle(msgSend, FunctionDescriptor.of(ID, ID, ID));
            sendLong = LINKER.downcallHandle(msgSend, FunctionDescriptor.of(ID, ID, ID, ID));

            // called again when the window is rebuilt (dark / light switch): the old one may still be in the list, so take the visible one
            window = 0;
            long windows = msg(msg(cls("NSApplication"), "sharedApplication"), "windows");
            long count = msg(windows, "count");
            for (long i = 0; i < count && window == 0; i++) {
                long w = (long) sendLong.invokeExact(windows, sel("objectAtIndex:"), i);
                if (title.equals(string(msg(w, "title"))) && (msg(w, "isVisible") & 0xff) != 0) window = w;
            }
            if (window == 0) return false;

            // AppKit wants its windows changed on the main thread, which is not Swing's: run onMain there
            SymbolLookup system = SymbolLookup.libraryLookup("/usr/lib/libSystem.B.dylib", Arena.global());
            MethodHandle async = LINKER.downcallHandle(system.find("dispatch_async_f").orElseThrow(),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment mainQueue = system.find("_dispatch_main_q").orElseThrow();
            MemorySegment callback = LINKER.upcallStub(
                MethodHandles.lookup().findStatic(MacTitleBar.class, "onMain", MethodType.methodType(void.class, MemorySegment.class)),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS), Arena.global());
            async.invokeExact(mainQueue, MemorySegment.NULL, callback);
            return true;
        } catch (Throwable notThisTime) { /* the plain, thin title bar stays */ }
        return false;
    }

    /** On AppKit's main thread: the toolbar, then its style. */
    private static void onMain(MemorySegment unused) {
        try {
            long toolbar = msg(msg(cls("NSToolbar"), "alloc"), "init");
            long none = (long) sendLong.invokeExact(window, sel("setToolbar:"), toolbar);
            none = (long) sendLong.invokeExact(window, sel("setToolbarStyle:"), UNIFIED);
        } catch (Throwable ignored) { /* keep the window as it is */ }
    }

    private static long cls(String name) throws Throwable {
        try (Arena a = Arena.ofConfined()) { return (long) getClass.invokeExact(a.allocateFrom(name)); }
    }

    private static long sel(String name) throws Throwable {
        try (Arena a = Arena.ofConfined()) { return (long) selector.invokeExact(a.allocateFrom(name)); }
    }

    private static long msg(long target, String name) throws Throwable {
        return (long) send.invokeExact(target, sel(name));
    }

    private static String string(long nsString) throws Throwable {
        if (nsString == 0) return "";
        long utf8 = msg(nsString, "UTF8String");
        return utf8 == 0 ? "" : MemorySegment.ofAddress(utf8).reinterpret(Long.MAX_VALUE).getString(0);
    }
}
