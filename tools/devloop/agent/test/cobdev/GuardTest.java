package cobdev;

/** Run by {@code cobdev selftest} (plain javac + java, no game, no JUnit). Exits 1 on the first failure. */
public final class GuardTest {

    private static final int PORT = 47821;
    private static final String HOST = "127.0.0.1:" + PORT;

    private static int checks;

    public static void main(String[] args) {
        // A request as cobdev sends it.
        allowed(Guard.refusal("GET", HOST, null, "1", PORT));
        allowed(Guard.refusal("POST", HOST, null, "1", PORT));
        allowed(Guard.refusal("GET", "localhost:" + PORT, null, "1", PORT));
        allowed(Guard.refusal("GET", "127.0.0.1:5000", null, "1", 5000));

        // Each refusal alone.
        refused(Guard.refusal("OPTIONS", HOST, null, "1", PORT)); // a preflight never succeeds
        refused(Guard.refusal("options", HOST, null, "1", PORT));
        refused(Guard.refusal("GET", HOST, null, null, PORT));    // no X-Cobdev header: a blind GET
        refused(Guard.refusal("GET", HOST, "http://evil.example", "1", PORT));
        refused(Guard.refusal("GET", "evil.example:" + PORT, null, "1", PORT)); // DNS rebinding

        // The marker is exactly "1".
        refused(Guard.refusal("GET", HOST, null, "", PORT));
        refused(Guard.refusal("GET", HOST, null, "0", PORT));
        refused(Guard.refusal("GET", HOST, null, "true", PORT));
        refused(Guard.refusal("GET", HOST, null, " 1", PORT));

        // Any Origin, whatever its value: sandboxed pages send the literal "null".
        refused(Guard.refusal("GET", HOST, "null", "1", PORT));
        refused(Guard.refusal("GET", HOST, "", "1", PORT));
        refused(Guard.refusal("GET", HOST, "http://" + HOST, "1", PORT));

        // Host is exactly 127.0.0.1:<port> or localhost:<port>.
        refused(Guard.refusal("GET", "127.0.0.1:" + (PORT + 1), null, "1", PORT));
        refused(Guard.refusal("GET", "localhost:" + (PORT + 1), null, "1", PORT));
        refused(Guard.refusal("GET", null, null, "1", PORT));
        refused(Guard.refusal("GET", "", null, "1", PORT));
        refused(Guard.refusal("GET", "127.0.0.1", null, "1", PORT));
        refused(Guard.refusal("GET", "localhost", null, "1", PORT));
        refused(Guard.refusal("GET", "127.0.0.1:" + PORT + ".evil.example", null, "1", PORT));
        refused(Guard.refusal("GET", "x127.0.0.1:" + PORT, null, "1", PORT));
        refused(Guard.refusal("GET", "0.0.0.0:" + PORT, null, "1", PORT));

        System.out.println("GuardTest: " + checks + " checks passed");
    }

    private static void allowed(String result) {
        checks++;
        if (result != null) fail("expected allowed, got: " + result);
    }

    private static void refused(String result) {
        checks++;
        if (result == null || result.isEmpty()) fail("expected a refusal");
    }

    private static void fail(String msg) {
        StackTraceElement at = new Throwable().getStackTrace()[2];
        System.err.println("GuardTest FAILED at line " + at.getLineNumber() + ": " + msg);
        System.exit(1);
    }
}
