import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * The launcher's entry point when the Mac app starts it on Java 22 or later. The app's start script sets CFProcessPath, so
 * macOS takes the .app, not Java, as this process's bundle: Java then leaves the Dock icon alone, and the Dock shows the
 * app's own icon in the look the system asks for (default, dark, tinted, clear). macOS reads the variable as the process
 * starts; it is removed here before anything reads the environment, so Bitwig, Patchbay and everything else started from
 * the launcher don't inherit it (they would take the launcher for their own bundle).
 */
final class MacStart {
    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        MethodHandle unsetenv = linker.downcallHandle(linker.defaultLookup().find("unsetenv").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        try (Arena a = Arena.ofConfined()) {
            int ignored = (int) unsetenv.invokeExact(a.allocateFrom("CFProcessPath"));
        }
        // the first read of the environment: Java's copy for child processes is taken now, without the variable
        if (System.getenv("CFProcessPath") != null) throw new IllegalStateException("CFProcessPath could not be removed");
        PatchbayLauncher.main(args);
    }
}
