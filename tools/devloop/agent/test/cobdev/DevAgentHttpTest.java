package cobdev;

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Run by {@code cobdev selftest} (plain javac + java, no game, no JUnit). The agent's own handler behind a real
 * {@link HttpServer} on an ephemeral loopback port. Requests a browser could be made to send are refused before
 * any route runs; a request as cobdev sends it reaches the router. Exits 1 on the first failure.
 */
public final class DevAgentHttpTest {

    private static int checks;
    private static int port;
    private static File run;

    public static void main(String[] args) throws Exception {
        // Game.restart() writes restart-requested here before it calls the game: proof that a /restart was routed.
        run = Files.createTempDirectory("cobdev-http-test").toFile();
        run.deleteOnExit();
        System.setProperty("cobdev.run", run.getPath());
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", DevAgent::handle);
        server.start();
        port = server.getAddress().getPort();
        DevAgent.setPort(port);
        String host = "127.0.0.1:" + port;
        try {
            // A blind GET (an image tag): no X-Cobdev header.
            refusedReply(url("GET", "/restart", null), "X-Cobdev");
            refusedReply(url("GET", "/status", null), "X-Cobdev");
            // A "simple" cross-origin POST: Origin, no custom header.
            refusedReply(raw("POST", "/restart", host, "http://evil.example", null, "a=1"), "Origin");
            // Origin is refused even with the marker; sandboxed pages send the literal "null".
            refusedReply(raw("GET", "/restart", host, "http://evil.example", "1", null), "Origin");
            refusedReply(raw("GET", "/restart", host, "null", "1", null), "Origin");
            // The preflight a custom header forces, and any other OPTIONS.
            Reply pre = raw("OPTIONS", "/restart", host, "http://evil.example", null, null,
                    "Access-Control-Request-Method: GET", "Access-Control-Request-Headers: x-cobdev");
            refusedReply(pre, "OPTIONS");
            refusedReply(raw("OPTIONS", "/main", host, null, "1", null), "OPTIONS");
            // DNS rebinding: the page's own name in Host.
            refusedReply(raw("GET", "/restart", "evil.example:" + port, null, "1", null), "Host");
            refusedReply(raw("GET", "/restart", "127.0.0.1:" + (port == 65535 ? 1 : port + 1), null, "1", null), "Host");
            refusedReply(raw("GET", "/restart", null, null, "1", null), "Host");
            // An empty marker.
            refusedReply(raw("GET", "/restart", host, null, "", null), "X-Cobdev");

            // As cobdev sends it: the router's own 409 for /main, a route that throws before any game call.
            passedThrough(url("GET", "/main", "1"));
            passedThrough(url("POST", "/main?x=1", "1"));
            passedThrough(raw("GET", "/main", host, null, "1", null));
            passedThrough(raw("POST", "/main", "localhost:" + port, null, "1", "a=1&b=2"));
        } finally {
            server.stop(0);
        }
        System.out.println("DevAgentHttpTest: " + checks + " checks passed");
    }

    private static void refusedReply(Reply r, String reason) {
        same(403, r.code, r);
        checks++;
        for (String[] h : r.headers) {
            if (h[0].toLowerCase(Locale.ROOT).startsWith("access-control-")) fail("a refusal carries " + h[0], r);
        }
        same("application/json", r.header("Content-Type"), r);
        contains(r.body, "\"ok\":false", r);
        contains(r.body, "refused: ", r);
        contains(r.body, reason, r);
        contains(r.body, "this API serves cobdev only (update cobdev if this is cobdev)", r);
        checks++;
        if (new File(run, "restart-requested").exists()) fail("a refused request reached Game.restart()", r);
    }

    private static void passedThrough(Reply r) {
        same(409, r.code, r);
        contains(r.body, "unknown endpoint /main", r);
    }

    /** Through the JDK's own client: it sends Host 127.0.0.1:port and no Origin, as cobdev's urllib does. */
    private static Reply url(String method, String path, String marker) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection(Proxy.NO_PROXY);
        c.setRequestMethod(method);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(10_000);
        if (marker != null) c.setRequestProperty("X-Cobdev", marker);
        if ("POST".equals(method)) {
            c.setDoOutput(true);
            try (OutputStream out = c.getOutputStream()) {
                out.write("a=1".getBytes(StandardCharsets.UTF_8));
            }
        }
        Reply r = new Reply();
        r.code = c.getResponseCode();
        for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
            if (e.getKey() == null) continue;
            for (String v : e.getValue()) r.headers.add(new String[] {e.getKey(), v});
        }
        InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
        r.body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        c.disconnect();
        return r;
    }

    /** By hand over a socket, for headers the JDK client will not send (Host, Origin) or will not omit. */
    private static Reply raw(String method, String path, String host, String origin, String marker, String body,
                             String... extra) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(10_000);
            StringBuilder req = new StringBuilder(method + " " + path + " HTTP/1.1\r\n");
            if (host != null) req.append("Host: ").append(host).append("\r\n");
            if (origin != null) req.append("Origin: ").append(origin).append("\r\n");
            if (marker != null) req.append("X-Cobdev: ").append(marker).append("\r\n");
            for (String h : extra) req.append(h).append("\r\n");
            byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            if (body != null) {
                req.append("Content-Type: application/x-www-form-urlencoded\r\n");
                req.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(payload);
            out.flush();
            return Reply.parse(s.getInputStream());
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
        return buf.toByteArray();
    }

    private static final class Reply {
        int code;
        final List<String[]> headers = new ArrayList<>();
        String body = "";

        String header(String name) {
            for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) return h[1];
            return null;
        }

        /** Status line and headers, then exactly Content-Length body bytes. */
        static Reply parse(InputStream in) throws IOException {
            Reply r = new Reply();
            String status = line(in);
            String[] parts = status.split(" ", 3);
            if (parts.length < 2) throw new IOException("bad status line: " + status);
            r.code = Integer.parseInt(parts[1]);
            String l;
            while (!(l = line(in)).isEmpty()) {
                int colon = l.indexOf(':');
                r.headers.add(new String[] {l.substring(0, colon).trim(), l.substring(colon + 1).trim()});
            }
            String len = r.header("Content-Length");
            byte[] b = new byte[len == null ? 0 : Integer.parseInt(len)];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) throw new IOException("reply ended after " + off + " of " + b.length + " bytes");
                off += n;
            }
            r.body = new String(b, StandardCharsets.UTF_8);
            return r;
        }

        private static String line(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') sb.append((char) c);
            if (c < 0 && sb.length() == 0) throw new IOException("connection closed without a reply");
            return sb.toString();
        }

        @Override
        public String toString() {
            return code + " " + body.trim();
        }
    }

    private static void same(Object expected, Object actual, Reply r) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            fail("expected " + expected + ", got " + actual, r);
        }
    }

    private static void contains(String text, String part, Reply r) {
        checks++;
        if (text == null || !text.contains(part)) fail("expected the reply to contain \"" + part + "\"", r);
    }

    private static void fail(String msg, Reply r) {
        int line = -1;
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            if (e.getMethodName().equals("main")) line = e.getLineNumber();
        }
        System.err.println("DevAgentHttpTest FAILED at line " + line + ": " + msg + "; reply: " + r);
        System.exit(1);
    }
}
