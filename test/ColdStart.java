import java.lang.reflect.*;
import javax.swing.*;

/**
 * Starts the whole launcher, opens Browse (mods, devices, themes) and Sources, and quits after the given seconds;
 * with -Dlauncher.timing each list prints when it is shown. Measures a cold start with an empty launcher.data
 * (count the API requests around it with `gh api rate_limit`). Not shipped.
 * java -cp build/classes:build/test -Dlauncher.data=/tmp/x -Dlauncher.timing=1 ColdStart 60
 */
public class ColdStart {
    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        Object[] app = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                Theme.loadFonts();
                Theme.palette(false);
                Theme.install();
                Constructor<PatchbayLauncher> c = PatchbayLauncher.class.getDeclaredConstructor();
                c.setAccessible(true);
                app[0] = c.newInstance();
                call(app[0], "show");
                call(app[0], "select", "browse:mods");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        for (String tab : new String[] { "browse:devices", "browse:themes", "sources", "browse:mods" }) {
            Thread.sleep(seconds * 1000L / 5);
            SwingUtilities.invokeAndWait(() -> { try { call(app[0], "select", tab); } catch (Exception e) { throw new RuntimeException(e); } });
        }
        Thread.sleep(seconds * 1000L / 5);
        System.exit(0);
    }

    static void call(Object o, String name, Object... a) throws Exception {
        for (Method m : o.getClass().getDeclaredMethods())
            if (m.getName().equals(name) && m.getParameterCount() == a.length) { m.setAccessible(true); m.invoke(o, a); return; }
        throw new NoSuchMethodException(name);
    }
}
