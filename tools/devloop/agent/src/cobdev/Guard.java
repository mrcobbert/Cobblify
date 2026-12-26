package cobdev;

/**
 * Who may use the control API: {@code cobdev} on this machine, never a web page in the user's browser.
 *
 * <p>A page can make the browser send a cross-origin GET (an image, a link) or a "simple" POST without reading the
 * reply. {@code cobdev} sends the custom header {@code X-Cobdev: 1}, which a page can only add through a CORS
 * preflight ({@code OPTIONS}, sent without that header), and this API never grants one. Browsers send
 * {@code Origin} on cross-origin fetches and POSTs; {@code cobdev} never does. DNS rebinding sends the page's own
 * name in {@code Host}, so only the loopback names {@code cobdev} uses are accepted.
 */
final class Guard {

    private Guard() {
    }

    /** Null to allow the request, or why it is refused. Pure: the caller passes the request's own values. */
    static String refusal(String method, String host, String origin, String marker, int port) {
        if ("OPTIONS".equalsIgnoreCase(method)) return "OPTIONS request";
        if (origin != null) return "Origin header present";
        if (!"1".equals(marker)) return "no X-Cobdev: 1 header";
        if (!("127.0.0.1:" + port).equals(host) && !("localhost:" + port).equals(host)) {
            return "Host is not 127.0.0.1:" + port + " or localhost:" + port;
        }
        return null;
    }
}
