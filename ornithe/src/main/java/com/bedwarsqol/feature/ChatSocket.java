package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatLink;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.ChatUrl;
import com.bedwarsqol.stats.Tls;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * One Cobblify Chat WebSocket on JDK sockets only (TASK C6; PLAN 2026-12-01 "ChatSocket", Amendments 2, 5, 9 and 18;
 * PLAN 2026-12-02 "ChatSocket on JDK sockets"). It uses no Netty class, so the Netty versions the game and its mods
 * load (Minecraft's 4.0.23 next to a mod's nested 4.2) cannot break it, and it never touches a Minecraft type.
 *
 * <ul>
 *   <li>One daemon thread per socket, named {@code cobblify-chat}, started by {@link #open}: it looks the host up,
 *       connects ({@link #CONNECT_TIMEOUT_MS}), runs TLS, sends the upgrade and then reads frames. So {@link #open}
 *       never blocks its caller (the client thread).</li>
 *   <li>{@code wss}: an {@link SSLSocket} layered on the connected socket from {@link Tls#sslContext()} (the bundled
 *       truststore), for the URL's host and port, with SNI and HTTPS endpoint identification, so a certificate for
 *       another name fails the handshake; the JDK's default TLS versions (1.2 and 1.3). Plain {@code ws} only to a
 *       loopback host (the local smoke relay).</li>
 *   <li>The upgrade is an RFC 6455 HTTP/1.1 request with {@code Authorization: Bearer <ticket>}; the answer must be
 *       101 with the right {@code Sec-WebSocket-Accept}. Any other status ends the attempt as refused with it.</li>
 *   <li>Frames per RFC 6455: every client frame is masked with a fresh {@link SecureRandom} key; server frames must
 *       be unmasked (a masked one fails the connection with close 1002); text over {@link #MAX_SEND_BYTES} is never
 *       sent; a server frame or message over {@link #MAX_FRAME_PAYLOAD} closes with 1009; fragmented text is
 *       reassembled; invalid UTF-8 closes with 1007. Text goes to the {@link Listener} on the socket's thread. A ping
 *       is answered with a pong; every frame (pongs included) counts as a read. A close frame's code is recorded and
 *       answered with a close.</li>
 *   <li>Liveness: from {@link #open}, one shared daemon timer thread ({@code cobblify-chat-timer}) checks each socket
 *       every {@link ChatLink#CHECK_EVERY_MS} with {@link ChatLink}: ping every 30 s, close as dead after 75 s without
 *       a read, close while a Rewind recording plays (and never connect while one does). An upgrade without an
 *       answer within {@link #HANDSHAKE_TIMEOUT_MS} closes too.</li>
 *   <li>Every attempt ends exactly once ({@link #ended()}): with the HTTP status of a refused upgrade
 *       ({@link #refusedStatus()}), or with the close code it got, or {@link #ABNORMAL} (1006) when no close frame
 *       arrived or it never connected. The owner (ChatRelay) polls that from the client thread.</li>
 * </ul>
 * Writes (a text frame, a ping, a close) happen on the calling thread under one lock: a frame is at most about 1 KB,
 * so the write is a copy into the kernel's send buffer. Aborts close the underlying TCP socket, which unblocks any
 * read or write in progress. Nothing here logs the ticket or a frame's text.
 */
public final class ChatSocket {

    /** Close code when no close frame arrived (RFC 6455 1006). */
    public static final int ABNORMAL = 1006;
    /** Close frame without a status code (RFC 6455 1005). */
    public static final int NO_STATUS = 1005;
    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final long HANDSHAKE_TIMEOUT_MS = 15_000L;
    /** Server frames are about 1 KB; a frame or message larger than this is refused (close 1009). */
    static final int MAX_FRAME_PAYLOAD = 64 * 1024;
    /** The relay closes on a frame over 1 KB, so a longer text frame is never sent. */
    static final int MAX_SEND_BYTES = ChatProtocol.MAX_FRAME_BYTES;
    private static final int MAX_HTTP_RESPONSE = 8192;
    private static final String ACCEPT_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private static final int OP_CONTINUATION = 0x0;
    private static final int OP_TEXT = 0x1;
    private static final int OP_BINARY = 0x2;
    private static final int OP_CLOSE = 0x8;
    private static final int OP_PING = 0x9;
    private static final int OP_PONG = 0xA;

    private static final int CLOSE_NORMAL = 1000;
    private static final int CLOSE_PROTOCOL = 1002;
    private static final int CLOSE_BAD_DATA = 1007;
    private static final int CLOSE_TOO_BIG = 1009;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Text frames, on the socket's thread. */
    public interface Listener {
        void onText(ChatSocket socket, String text);
    }

    /** A host name lookup. */
    interface Resolver {
        InetAddress resolve(String host) throws IOException;
    }

    /** The one shared daemon timer for every socket's liveness check, created on first use. */
    private static final class Timer {
        static final ScheduledThreadPoolExecutor EXEC = create();

        private static ScheduledThreadPoolExecutor create() {
            ScheduledThreadPoolExecutor e = new ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "cobblify-chat-timer");
                t.setDaemon(true);
                return t;
            });
            e.setRemoveOnCancelPolicy(true);
            return e;
        }
    }

    private final int generation;
    private final BooleanSupplier muted;
    private final Listener listener;
    private final LongSupplier clock;
    private final long createdAt;
    /** Liveness; used by the socket's thread (reads) and the timer (checks), always under its own lock. */
    private final ChatLink link;
    private final Object writeLock = new Object();

    /** The TCP socket (closing it aborts everything), and the stream frames are written to once upgraded. */
    private volatile Socket raw;
    private volatile OutputStream out;
    private volatile ScheduledFuture<?> checks;
    private volatile boolean opened;
    private volatile boolean ended;
    private volatile int closeCode = ABNORMAL;
    private volatile int refusedStatus;
    private volatile boolean closedForPlayback;
    private volatile boolean closeRequested;
    private volatile int pongs;
    /** Set when a close frame arrived (its code, or {@link #NO_STATUS}); read when the attempt ends. */
    private volatile int receivedClose = -1;
    /** A close frame was written (or the stream broke); nothing is written after it. Set under {@link #writeLock}. */
    private volatile boolean closeSent;

    private ChatSocket(int generation, BooleanSupplier muted, Listener listener, LongSupplier clock) {
        this.generation = generation;
        this.muted = muted;
        this.listener = listener;
        this.clock = clock;
        this.createdAt = clock.getAsLong();
        this.link = new ChatLink(createdAt);
    }

    /**
     * Opens a socket to {@code wsUrl} ({@code wss://host/ws}, or {@code ws://} to a loopback host) with {@code ticket}
     * on its own daemon thread. Never throws; a URL that cannot be used, or a recording playing, ends the attempt at
     * once.
     */
    public static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted,
                                  Listener listener) {
        return open(wsUrl, ticket, generation, muted, listener, ChatSocket::monotonicMs, ChatLink.CHECK_EVERY_MS,
                InetAddress::getByName);
    }

    /** With a clock and a check period (tests). */
    static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted, Listener listener,
                           LongSupplier clock, long checkEveryMs) {
        return open(wsUrl, ticket, generation, muted, listener, clock, checkEveryMs, InetAddress::getByName);
    }

    /** With a host name lookup as well (tests). */
    static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted, Listener listener,
                           LongSupplier clock, long checkEveryMs, Resolver resolver) {
        ChatSocket s = new ChatSocket(generation, muted, listener, clock);
        if (muted.getAsBoolean()) {
            s.closedForPlayback = true;
            s.end(ABNORMAL);
            return s;
        }
        Target t = Target.of(wsUrl);
        if (t == null || ticket == null) {
            s.end(ABNORMAL);
            return s;
        }
        try {
            s.checks = Timer.EXEC.scheduleWithFixedDelay(s::check, checkEveryMs, checkEveryMs,
                    TimeUnit.MILLISECONDS);
            Thread thread = new Thread(() -> s.run(t, ticket, resolver), "cobblify-chat");
            thread.setDaemon(true);
            thread.start();
        } catch (RuntimeException | Error e) { // the timer refused the task, or no thread could start
            DiagLog.log("chat: socket start failed " + e.getClass().getSimpleName());
            s.end(ABNORMAL);
        }
        return s;
    }

    /**
     * An attempt that has already ended, for {@code ChatRelayTest}: refused with HTTP {@code refusedStatus} when it
     * is above 0, else closed with {@code closeCode}. Set through the same {@link #refuse}/{@link #end} as a real one.
     */
    static ChatSocket endedForTest(int generation, int closeCode, int refusedStatus) {
        ChatSocket s = new ChatSocket(generation, () -> false, null, ChatSocket::monotonicMs);
        if (refusedStatus > 0) {
            s.refuse(refusedStatus);
        }
        s.end(closeCode);
        return s;
    }

    // ------------------------------------------------------------------ state (any thread)

    /** The lifecycle generation this socket was opened for. */
    public int generation() {
        return generation;
    }

    /** The upgrade completed (it may have ended since). */
    public boolean opened() {
        return opened;
    }

    /** Open now: upgraded, not ended, socket not closed, no close frame sent. */
    public boolean isOpen() {
        Socket r = raw;
        return opened && !ended && r != null && !r.isClosed() && out != null && !closeSent;
    }

    /** The flags {@link #isOpen()} reads, for the diagnostic log: no ticket, name or text. */
    String describe() {
        Socket r = raw;
        return "opened=" + opened + " ended=" + ended + " tcp=" + (r == null ? "none" : r.isClosed() ? "closed" : "up")
                + " out=" + (out != null) + " closeSent=" + closeSent;
    }

    /** The attempt is over; {@link #refusedStatus()} or {@link #closeCode()} says how. */
    public boolean ended() {
        return ended;
    }

    /** The close code (valid once {@link #ended()} and not refused). */
    public int closeCode() {
        return closeCode;
    }

    /** The HTTP status of a refused upgrade, or 0. */
    public int refusedStatus() {
        return refusedStatus;
    }

    /** Closed (or never opened) because a Rewind recording plays. */
    public boolean closedForPlayback() {
        return closedForPlayback;
    }

    /** Sends a text frame; false when not open or when the text is over {@link #MAX_SEND_BYTES} as UTF-8. */
    public boolean send(String text) {
        if (text == null || !isOpen()) {
            return false;
        }
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_SEND_BYTES) {
            return false;
        }
        return write(OP_TEXT, payload);
    }

    /** Closes the socket (a close frame 1000 first when open). The attempt then ends. */
    public void close() {
        closeRequested = true;
        if (isOpen()) {
            write(OP_CLOSE, closePayload(CLOSE_NORMAL));
        }
        shut();
    }

    /** Sends a protocol ping now (the liveness check does this every 30 s); false when not open. */
    boolean sendPing() {
        return isOpen() && write(OP_PING, new byte[0]);
    }

    /** Pongs received. */
    int pongs() {
        return pongs;
    }

    // ------------------------------------------------------------------ TLS

    /**
     * The TLS socket for {@code host} over the connected {@code raw} socket, not yet handshaken: from
     * {@link Tls#sslContext()} (the bundled truststore), the host and port as the peer, client mode, SNI for the host
     * and HTTPS endpoint identification. Closing it closes {@code raw}. The JDK's default protocol versions.
     */
    static SSLSocket tlsSocket(Socket raw, String host, int port) throws IOException {
        SSLContext ctx = Tls.sslContext();
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
        s.setUseClientMode(true);
        SSLParameters p = s.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        p.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
        s.setSSLParameters(p);
        return s;
    }

    // ------------------------------------------------------------------ connect

    /** The parts of a usable socket URL. */
    static final class Target {
        final URI uri;
        final String host;
        final int port;
        final boolean tls;

        private Target(URI uri, String host, int port, boolean tls) {
            this.uri = uri;
            this.host = host;
            this.port = port;
            this.tls = tls;
        }

        /** {@code wss://host[:port]/path}, or {@code ws://} to a loopback host; otherwise null. */
        static Target of(String url) {
            if (url == null) {
                return null;
            }
            URI u;
            try {
                u = new URI(url.trim());
            } catch (Exception e) {
                return null;
            }
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost();
            if (host == null || host.isEmpty() || u.getRawUserInfo() != null) {
                return null;
            }
            boolean tls = scheme.equals("wss");
            if (!tls && !(scheme.equals("ws") && ChatUrl.isLoopback(host))) {
                return null;
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            int port = u.getPort() >= 0 ? u.getPort() : tls ? 443 : 80;
            return new Target(u, host, port, tls);
        }

        /** The {@code Host} header: the URL's host (bracketed for IPv6), with the port unless it is the default. */
        String hostHeader() {
            String h = uri.getHost();
            return port == (tls ? 443 : 80) ? h : h + ":" + port;
        }

        /** The request target: the raw path ({@code /} when empty) and query. */
        String requestTarget() {
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        }
    }

    /**
     * The socket's thread: lookup, connect, TLS, upgrade, then frames until the connection ends. A {@link #close()}
     * that arrives before the TCP socket exists is seen after the lookup and once the socket is assigned; after that,
     * closing the socket aborts whatever blocks.
     */
    private void run(Target t, String ticket, Resolver resolver) {
        try {
            if (closeRequested || ended) {
                return;
            }
            InetAddress address;
            try {
                address = resolver.resolve(t.host);
            } catch (IOException | RuntimeException e) {
                DiagLog.log("chat: lookup failed " + e.getClass().getSimpleName());
                return;
            }
            if (closeRequested || ended || address == null) {
                return;
            }
            Socket tcp = new Socket();
            raw = tcp;
            if (closeRequested || ended) {
                return; // close() ran before the socket was assigned and found none
            }
            tcp.setTcpNoDelay(true);
            tcp.setSoTimeout((int) HANDSHAKE_TIMEOUT_MS); // a backstop; the timer's handshake check comes first
            tcp.connect(new InetSocketAddress(address, t.port), CONNECT_TIMEOUT_MS);
            Socket s = tcp;
            if (t.tls) {
                SSLSocket ssl = tlsSocket(tcp, t.host, t.port);
                ssl.startHandshake();
                s = ssl;
            }
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream o = s.getOutputStream();
            if (!upgrade(t, ticket, in, o)) {
                return;
            }
            tcp.setSoTimeout(0); // liveness is ChatLink's from here
            out = o;
            opened = true;
            if (closeRequested) {
                close();
                return;
            }
            readFrames(in);
        } catch (Throwable e) { // an I/O error, or anything else: the attempt must still end
            if (!closeRequested && !ended) {
                DiagLog.log("chat: socket error " + e.getClass().getSimpleName());
            }
        } finally {
            shut();
        }
    }

    /** Sends the upgrade and checks its answer; false (refused or rejected) ends the attempt. */
    private boolean upgrade(Target t, String ticket, InputStream in, OutputStream o) throws IOException {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        String key = Base64.getEncoder().encodeToString(nonce);
        StringBuilder request = new StringBuilder("GET ").append(t.requestTarget()).append(" HTTP/1.1\r\n");
        line(request, "Host", t.hostHeader());
        line(request, "Upgrade", "websocket");
        line(request, "Connection", "Upgrade");
        line(request, "Sec-WebSocket-Key", key);
        line(request, "Sec-WebSocket-Version", "13");
        line(request, "Authorization", "Bearer " + ticket);
        request.append("\r\n");
        o.write(request.toString().getBytes(StandardCharsets.UTF_8));
        o.flush();

        String head = readHead(in);
        String[] lines = head.split("\r\n");
        int status = status(lines[0]);
        if (status < 0) {
            DiagLog.log("chat: upgrade rejected bad status line");
            return false;
        }
        if (status != 101) {
            refuse(status);
            return false;
        }
        String upgrade = header(lines, "Upgrade");
        String connection = header(lines, "Connection");
        String accept = header(lines, "Sec-WebSocket-Accept");
        if (upgrade == null || !upgrade.equalsIgnoreCase("websocket") || connection == null
                || !connection.toLowerCase(Locale.ROOT).contains("upgrade")) {
            DiagLog.log("chat: upgrade rejected headers");
            return false;
        }
        if (!acceptFor(key).equals(accept)) {
            DiagLog.log("chat: upgrade rejected accept");
            return false;
        }
        return true;
    }

    private static void line(StringBuilder request, String name, String value) {
        request.append(name).append(": ").append(value).append("\r\n");
    }

    /** The response head up to the blank line, at most {@link #MAX_HTTP_RESPONSE} bytes; the body stays unread. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int c = in.read();
            if (c < 0) {
                throw new EOFException("response head");
            }
            if (b.size() >= MAX_HTTP_RESPONSE) {
                throw new IOException("response head too long");
            }
            b.write(c);
            matched = (c == (matched % 2 == 0 ? '\r' : '\n')) ? matched + 1 : (c == '\r' ? 1 : 0);
        }
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    /** The code of {@code HTTP/1.x NNN reason}, or -1. */
    private static int status(String line) {
        if (!line.startsWith("HTTP/1.")) {
            return -1;
        }
        String[] parts = line.split(" ", 3);
        if (parts.length < 2 || parts[1].length() != 3) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String header(String[] lines, String name) {
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0 && lines[i].substring(0, c).trim().equalsIgnoreCase(name)) {
                return lines[i].substring(c + 1).trim();
            }
        }
        return null;
    }

    /** RFC 6455 4.2.2: base64 of SHA-1 over the key and the GUID. */
    static String acceptFor(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return Base64.getEncoder().encodeToString(
                    sha1.digest((key + ACCEPT_GUID).getBytes(StandardCharsets.ISO_8859_1)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every JVM has SHA-1
        }
    }

    // ------------------------------------------------------------------ frames (the socket's thread)

    /** Reads frames until a close frame, a protocol error or the end of the stream. */
    private void readFrames(InputStream in) throws IOException {
        ByteArrayOutputStream message = null;
        boolean messageIsText = false;
        while (true) {
            int b0 = in.read();
            if (b0 < 0) {
                return;
            }
            int b1 = readByte(in);
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            if ((b0 & 0x70) != 0) {
                fail(CLOSE_PROTOCOL, "reserved bits");
                return;
            }
            if ((b1 & 0x80) != 0) {
                fail(CLOSE_PROTOCOL, "masked server frame");
                return;
            }
            long len = b1 & 0x7F;
            if (len == 126) {
                len = (readByte(in) << 8) | readByte(in);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | readByte(in);
                }
            }
            boolean control = opcode >= OP_CLOSE;
            if (control && (!fin || len > 125)) {
                fail(CLOSE_PROTOCOL, "control frame");
                return;
            }
            if (len < 0 || len > MAX_FRAME_PAYLOAD) {
                fail(CLOSE_TOO_BIG, "frame too big");
                return;
            }
            byte[] payload = readFully(in, (int) len);
            synchronized (link) {
                link.onRead(clock.getAsLong());
            }
            switch (opcode) {
                case OP_TEXT:
                case OP_BINARY:
                    if (message != null) {
                        fail(CLOSE_PROTOCOL, "new message inside a fragmented one");
                        return;
                    }
                    if (fin) {
                        if (opcode == OP_TEXT && !deliver(payload)) {
                            return;
                        }
                    } else {
                        message = new ByteArrayOutputStream();
                        message.write(payload, 0, payload.length);
                        messageIsText = opcode == OP_TEXT;
                    }
                    break;
                case OP_CONTINUATION:
                    if (message == null) {
                        fail(CLOSE_PROTOCOL, "continuation without a message");
                        return;
                    }
                    if (message.size() + payload.length > MAX_FRAME_PAYLOAD) {
                        fail(CLOSE_TOO_BIG, "message too big");
                        return;
                    }
                    message.write(payload, 0, payload.length);
                    if (fin) {
                        byte[] whole = message.toByteArray();
                        message = null;
                        if (messageIsText && !deliver(whole)) {
                            return;
                        }
                    }
                    break;
                case OP_PING:
                    write(OP_PONG, payload);
                    break;
                case OP_PONG:
                    pongs++;
                    break;
                case OP_CLOSE:
                    if (payload.length == 1) {
                        fail(CLOSE_PROTOCOL, "close payload");
                        return;
                    }
                    int code = payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : NO_STATUS;
                    receivedClose = code;
                    write(OP_CLOSE, code == NO_STATUS ? new byte[0] : closePayload(code));
                    return;
                default:
                    fail(CLOSE_PROTOCOL, "opcode");
                    return;
            }
        }
    }

    /** Text to the listener; false (after a 1007 close) when it is not valid UTF-8. */
    private boolean deliver(byte[] utf8) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(utf8)).toString();
        } catch (CharacterCodingException e) {
            fail(CLOSE_BAD_DATA, "invalid UTF-8");
            return false;
        }
        try {
            listener.onText(this, text);
        } catch (RuntimeException e) {
            DiagLog.log("chat: listener failed " + e.getClass().getSimpleName());
        }
        return true;
    }

    /** Fails the connection (RFC 6455 7.1.7): a close with {@code code}; the attempt ends as {@link #ABNORMAL}. */
    private void fail(int code, String why) {
        DiagLog.log("chat: protocol error " + code + " " + why);
        write(OP_CLOSE, closePayload(code));
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException("frame");
        }
        return b;
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int at = 0;
        while (at < n) {
            int r = in.read(b, at, n - at);
            if (r < 0) {
                throw new EOFException("frame payload");
            }
            at += r;
        }
        return b;
    }

    private static byte[] closePayload(int code) {
        return new byte[]{(byte) (code >>> 8), (byte) code};
    }

    // ------------------------------------------------------------------ writes (any thread)

    /** One masked frame; false when there is no stream, a close was already sent, or the write failed. */
    private boolean write(int opcode, byte[] payload) {
        OutputStream o = out;
        if (o == null) {
            return false;
        }
        byte[] frame = maskedFrame(opcode, payload);
        synchronized (writeLock) {
            if (closeSent) {
                return false;
            }
            try {
                o.write(frame);
                o.flush();
            } catch (IOException e) {
                closeSent = true; // the stream is broken; the reader sees it too and ends the attempt
                return false;
            }
            if (opcode == OP_CLOSE) {
                closeSent = true;
            }
            return true;
        }
    }

    /** A final client frame (RFC 6455 5.2): FIN, the opcode, the mask bit and length, a fresh mask key, the payload. */
    static byte[] maskedFrame(int opcode, byte[] payload) {
        int n = payload.length;
        int header = n < 126 ? 2 : n < 65536 ? 4 : 10;
        byte[] f = new byte[header + 4 + n];
        f[0] = (byte) (0x80 | opcode);
        if (n < 126) {
            f[1] = (byte) (0x80 | n);
        } else if (n < 65536) {
            f[1] = (byte) (0x80 | 126);
            f[2] = (byte) (n >>> 8);
            f[3] = (byte) n;
        } else {
            f[1] = (byte) (0x80 | 127);
            for (int i = 0; i < 8; i++) {
                f[2 + i] = (byte) ((long) n >>> (8 * (7 - i)));
            }
        }
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        System.arraycopy(mask, 0, f, header, 4);
        for (int i = 0; i < n; i++) {
            f[header + 4 + i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        return f;
    }

    // ------------------------------------------------------------------ liveness (the timer thread)

    private void check() {
        if (ended) {
            cancelChecks();
            return;
        }
        long now = clock.getAsLong();
        boolean isMuted;
        try {
            isMuted = muted.getAsBoolean();
        } catch (RuntimeException e) {
            isMuted = false;
        }
        if (!opened) {
            if (isMuted) {
                closedForPlayback = true;
                shut();
            } else if (now - createdAt > HANDSHAKE_TIMEOUT_MS) {
                DiagLog.log("chat: handshake timeout");
                shut();
            }
            return;
        }
        ChatLink.Step step;
        synchronized (link) {
            step = link.check(now, isMuted);
        }
        switch (step) {
            case PING:
                write(OP_PING, new byte[0]);
                break;
            case DEAD:
                DiagLog.log("chat: link dead");
                shut();
                break;
            case MUTED:
                closedForPlayback = true;
                write(OP_CLOSE, closePayload(CLOSE_NORMAL));
                shut();
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ ending

    /**
     * Closes the TCP socket (any blocked read, write or connect on it fails at once) and ends the attempt with the
     * close code that arrived, or {@link #ABNORMAL}. A socket still in its host name lookup ends now; its thread
     * sees that when the lookup returns and never connects.
     */
    private void shut() {
        Socket r = raw;
        if (r != null) {
            try {
                r.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
        int code = receivedClose;
        end(code >= 0 ? code : ABNORMAL);
    }

    /** Ends the attempt once; the first outcome wins. */
    private synchronized void end(int code) {
        if (ended) {
            return;
        }
        if (refusedStatus == 0) {
            closeCode = code;
        }
        ended = true;
        cancelChecks();
    }

    private void cancelChecks() {
        ScheduledFuture<?> c = checks;
        if (c != null) {
            c.cancel(false);
        }
    }

    private synchronized void refuse(int status) {
        if (!ended && refusedStatus == 0) {
            refusedStatus = status;
        }
    }

    private static long monotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }
}
