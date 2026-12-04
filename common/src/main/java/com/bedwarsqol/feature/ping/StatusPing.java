package com.bedwarsqol.feature.ping;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The Minecraft 1.8 server-list status ping (protocol 47), as vanilla's {@code OldServerPinger} runs it: handshake
 * (next state 1), status request, read the status response, then ping/pong with an echoed long; only the ping/pong
 * leg is timed. Frames are a VarInt length then a VarInt packet id and the body; status has no compression. Pure
 * stream code: the caller owns the socket, its timeouts and closing it.
 */
public final class StatusPing {

    public static final int PROTOCOL = 47;
    public static final int DEFAULT_PORT = 25565;
    /** The handshake's host field holds at most 255 characters. */
    public static final int MAX_HOST = 255;
    /** The status response (JSON, read and dropped) may be at most this many bytes. */
    public static final int MAX_RESPONSE = 1 << 20;
    /** A pong is id + long: 9 bytes; anything much larger is not a pong. */
    public static final int MAX_PONG = 64;

    /** A clock in nanoseconds (System::nanoTime in the game, a fake in tests). */
    public interface Nanos {
        long now();
    }

    /**
     * Told the time left before every blocking read, in ms (at least 1), so the caller can bound that read (the game
     * sets the socket's read timeout to it, capped at its own per-read limit).
     */
    public interface Budget {
        void beforeRead(int remainingMs) throws IOException;
    }

    /** No per-read bound (tests on in-memory streams). */
    public static final Budget UNBOUNDED = remainingMs -> { };

    /** A host name and port from the server address the player typed. */
    public static final class HostPort {
        public final String host;
        public final int port;

        public HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private StatusPing() {
    }

    /**
     * {@code host}, {@code host:port}, {@code [v6]} or {@code [v6]:port}, as typed (no DNS, no SRV lookup); a bare
     * IPv6 address keeps its colons. A missing or bad port is {@link #DEFAULT_PORT}. Null for an empty address.
     */
    public static HostPort hostPort(String serverIp) {
        if (serverIp == null) return null;
        String s = serverIp.trim();
        if (s.isEmpty()) return null;
        String host = s, port = null;
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close > 0) {
                host = s.substring(1, close);
                String rest = s.substring(close + 1);
                if (rest.startsWith(":")) port = rest.substring(1);
            }
        } else {
            int first = s.indexOf(':');
            if (first >= 0 && first == s.lastIndexOf(':')) {
                host = s.substring(0, first);
                port = s.substring(first + 1);
            }
        }
        if (host.isEmpty()) return null;
        if (host.length() > MAX_HOST) host = host.substring(0, MAX_HOST);
        return new HostPort(host, parsePort(port));
    }

    private static int parsePort(String p) {
        if (p == null) return DEFAULT_PORT;
        try {
            int v = Integer.parseInt(p.trim());
            return v > 0 && v <= 0xFFFF ? v : DEFAULT_PORT;
        } catch (NumberFormatException e) {
            return DEFAULT_PORT;
        }
    }

    public static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    private static byte[] frame(ByteArrayOutputStream body) {
        ByteArrayOutputStream f = new ByteArrayOutputStream(body.size() + 5);
        writeVarInt(f, body.size());
        byte[] b = body.toByteArray();
        f.write(b, 0, b.length);
        return f.toByteArray();
    }

    /** Handshake: id 0, VarInt protocol 47, String host, unsigned short port, VarInt next state 1 (status). */
    public static byte[] handshake(String host, int port) {
        String h = host.length() > MAX_HOST ? host.substring(0, MAX_HOST) : host;
        byte[] hb = h.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream(hb.length + 12);
        writeVarInt(b, 0x00);
        writeVarInt(b, PROTOCOL);
        writeVarInt(b, hb.length);
        b.write(hb, 0, hb.length);
        b.write((port >>> 8) & 0xFF);
        b.write(port & 0xFF);
        writeVarInt(b, 1);
        return frame(b);
    }

    /** Status request: id 0, empty. */
    public static byte[] request() {
        ByteArrayOutputStream b = new ByteArrayOutputStream(1);
        writeVarInt(b, 0x00);
        return frame(b);
    }

    /** Ping: id 1, long payload (big-endian). */
    public static byte[] ping(long payload) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(9);
        writeVarInt(b, 0x01);
        for (int i = 7; i >= 0; i--) b.write((int) (payload >>> (i * 8)) & 0xFF);
        return frame(b);
    }

    /** A VarInt of at most 5 bytes, read without a deadline. */
    public static int readVarInt(InputStream in) throws IOException {
        return readVarInt(in, null, 0L, UNBOUNDED);
    }

    /**
     * A VarInt of at most 5 bytes whose fifth byte carries only the top 4 bits of an int (anything above overflows
     * 32 bits and is rejected). With a {@code clock}, each byte's read is bounded by the time left to
     * {@code deadlineNanos} through {@code budget}.
     */
    static int readVarInt(InputStream in, Nanos clock, long deadlineNanos, Budget budget) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            if (clock != null) budget.beforeRead(remainingMs(clock, deadlineNanos));
            int b = in.read();
            if (b < 0) throw new EOFException("end of stream in VarInt");
            if (i == 4 && (b & 0xF0) != 0) throw new IOException("VarInt overflows 32 bits");
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("VarInt too long");
    }

    /** Whole ms left to the deadline, at least 1; throws once it has passed. */
    private static int remainingMs(Nanos clock, long deadlineNanos) throws IOException {
        long left = deadlineNanos - clock.now();
        if (left <= 0) throw new IOException("deadline");
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, left / 1_000_000L));
    }

    private static int readVarInt(byte[] b, int[] pos) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            if (pos[0] >= b.length) throw new IOException("frame ends in VarInt");
            int x = b[pos[0]++] & 0xFF;
            if (i == 4 && (x & 0xF0) != 0) throw new IOException("VarInt overflows 32 bits");
            value |= (x & 0x7F) << (7 * i);
            if ((x & 0x80) == 0) return value;
        }
        throw new IOException("VarInt too long");
    }

    /** {@link #readFrame(InputStream, int, Nanos, long, Budget)} with no per-read bound. */
    public static byte[] readFrame(InputStream in, int max, Nanos clock, long deadlineNanos) throws IOException {
        return readFrame(in, max, clock, deadlineNanos, UNBOUNDED);
    }

    /**
     * One frame's body (id + data), length between 1 and {@code max}. Before every blocking read (length bytes
     * included) the time left to {@code deadlineNanos} goes to {@code budget}, and past the deadline it throws, so a
     * slow trickle cannot hold the probe open beyond it.
     */
    public static byte[] readFrame(InputStream in, int max, Nanos clock, long deadlineNanos, Budget budget)
            throws IOException {
        int len = readVarInt(in, clock, deadlineNanos, budget);
        if (len < 1 || len > max) throw new IOException("bad frame length " + len);
        byte[] body = new byte[len];
        int got = 0;
        while (got < len) {
            budget.beforeRead(remainingMs(clock, deadlineNanos));
            int n = in.read(body, got, len - got);
            if (n < 0) throw new EOFException("end of stream in frame");
            got += n;
        }
        if (clock.now() - deadlineNanos > 0) throw new IOException("deadline");
        return body;
    }

    /** The status response's packet id is 0 and its JSON string fits the frame. The JSON itself is not used. */
    public static void checkResponse(byte[] body) throws IOException {
        int[] pos = {0};
        if (readVarInt(body, pos) != 0x00) throw new IOException("not a status response");
        int n = readVarInt(body, pos);
        if (n < 0 || n != body.length - pos[0]) throw new IOException("bad status string");
    }

    /** The pong's packet id is 1 and it echoes {@code expected}. */
    public static void checkPong(byte[] body, long expected) throws IOException {
        int[] pos = {0};
        if (readVarInt(body, pos) != 0x01) throw new IOException("not a pong");
        if (body.length - pos[0] != 8) throw new IOException("bad pong length");
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (body[pos[0] + i] & 0xFF);
        if (v != expected) throw new IOException("pong does not echo the ping");
    }

    /**
     * Runs one status ping on the streams and returns the ping/pong round trip in whole ms (rounded). Throws on
     * anything malformed, a closed stream or the deadline. Sends nothing after the ping.
     */
    public static int measure(InputStream in, OutputStream out, String host, int port, long payload, Nanos clock,
                              long deadlineNanos) throws IOException {
        return measure(in, out, host, port, payload, clock, deadlineNanos, UNBOUNDED);
    }

    /** As above, each blocking read bounded through {@code budget} by the time left to the deadline. */
    public static int measure(InputStream in, OutputStream out, String host, int port, long payload, Nanos clock,
                              long deadlineNanos, Budget budget) throws IOException {
        byte[] hello = handshake(host, port);
        byte[] req = request();
        byte[] both = new byte[hello.length + req.length];
        System.arraycopy(hello, 0, both, 0, hello.length);
        System.arraycopy(req, 0, both, hello.length, req.length);
        out.write(both);
        out.flush();
        checkResponse(readFrame(in, MAX_RESPONSE, clock, deadlineNanos, budget));
        long sent = clock.now();
        out.write(ping(payload));
        out.flush();
        checkPong(readFrame(in, MAX_PONG, clock, deadlineNanos, budget), payload);
        long rtt = clock.now() - sent;
        return (int) Math.max(0L, (rtt + 500_000L) / 1_000_000L);
    }
}
