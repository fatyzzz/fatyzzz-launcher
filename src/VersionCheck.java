/** Self-check: the launcher's own version must not be offered as an update to itself. */
public final class VersionCheck {
    public static void main(String[] args) {
        check("0.9.10", "0.9.10", 0, "same launcher version is not newer");
        check("0.9.10", "0.9.9", 1, "0.9.10 is newer than 0.9.9");
        check("0.9.9", "0.9.10", -1, "0.9.9 is older than 0.9.10");
        check("0.36.0-dev.17", "0.36.0-dev.14", 1, "dev.17 is newer than dev.14");
        check("0.36.0", "0.36.0-dev.17", 1, "release is newer than its pre-release");
        check("1.0.0", "0.9.10", 1, "1.0.0 is newer than 0.9.10");
        System.out.println("VERSION_CHECK_OK");
    }
    private static void check(String a, String b, int want, String why) {
        int got = PatchbayLauncher.compareVersions(a, b);
        if (got != want) {
            throw new AssertionError("compareVersions(" + a + ", " + b + ") = " + got + ", want " + want + " (" + why + ")");
        }
    }
}
