package com.bedwarsqol.feature.ping;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The protocol-47 status ping codec, and one exchange against a local fake server (PLAN 2026-12-04-ping, A6, A10). */
public class StatusPingTest {

    private static final StatusPing.Nanos REAL = System::nanoTime;
    private static final long FAR = Long.MAX_VALUE / 4;

    private static byte[] varint(int v) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        StatusPing.writeVarInt(b, v);
        return b.toByteArray();
    }

    @Test
    public void varIntEdges() throws IOException {
        assertArrayEquals(new byte[]{0}, varint(0));
        assertArrayEquals(new byte[]{1}, varint(1));
        assertArrayEquals(new byte[]{0x7F}, varint(127));
        assertArrayEquals(new byte[]{(byte) 0x80, 0x01}, varint(128));
        assertArrayEquals(new byte[]{(byte) 0xFF, 0x01}, varint(255));
        assertArrayEquals(new byte[]{(byte) 0xDD, (byte) 0xC7, 0x01}, varint(25565));
        assertArrayEquals(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x07}, varint(Integer.MAX_VALUE));
        assertArrayEquals(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x0F}, varint(-1));
        for (int v : new int[]{0, 1, 127, 128, 25565, 2097151, Integer.MAX_VALUE, -1}) {
            assertEquals(v, StatusPing.readVarInt(new ByteArrayInputStream(varint(v))));
        }
    }

    @Test(expected = IOException.class)
    public void sixByteVarIntIsRejected() throws IOException {
        StatusPing.readVarInt(new ByteArrayInputStream(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01}));
    }

    @Test(expected = EOFException.class)
    public void truncatedVarIntIsRejected() throws IOException {
        StatusPing.readVarInt(new ByteArrayInputStream(new byte[]{(byte) 0x80}));
    }

    @Test
    public void handshakeBytesForHypixel() {
        byte[] host = "mc.hypixel.net".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream want = new ByteArrayOutputStream();
        want.write(1 + 1 + 1 + host.length + 2 + 1); // length: id, protocol, host len, host, port, next
        want.write(0x00);                             // id
        want.write(47);                               // protocol 47
        want.write(host.length);
        want.write(host, 0, host.length);
        want.write(0x63);                             // 25565 big-endian
        want.write(0xDD);
        want.write(0x01);                             // next state: status
        assertArrayEquals(want.toByteArray(), StatusPing.handshake("mc.hypixel.net", 25565));
    }

    @Test
    public void handshakeHostIsCappedAt255() {
        char[] c = new char[300];
        Arrays.fill(c, 'a');
        byte[] h = StatusPing.handshake(new String(c), 25565);
        // length varint (2 bytes for 262), id, protocol, host length varint (2 bytes for 255), 255 host bytes, port, next
        assertEquals(2 + 1 + 1 + 2 + 255 + 2 + 1, h.length);
    }

    @Test
    public void requestAndPingFrames() {
        assertArrayEquals(new byte[]{1, 0}, StatusPing.request());
        assertArrayEquals(new byte[]{9, 1, 0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xAB, (byte) 0xCD, (byte) 0xEF},
                StatusPing.ping(0x0123456789ABCDEFL));
    }

    private static byte[] responseFrame(String json) {
        byte[] j = json.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        StatusPing.writeVarInt(body, 0);
        StatusPing.writeVarInt(body, j.length);
        body.write(j, 0, j.length);
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        StatusPing.writeVarInt(f, body.size());
        byte[] b = body.toByteArray();
        f.write(b, 0, b.length);
        return f.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    @Test
    public void measureReadsResponseThenEchoedPong() throws IOException {
        byte[] server = concat(responseFrame("{\"version\":{\"protocol\":47}}"), StatusPing.ping(77L));
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final long[] clock = {0};
        StatusPing.Nanos fake = () -> clock[0] += 20_000_000L; // each read of the clock moves 20 ms
        int ms = StatusPing.measure(new ByteArrayInputStream(server), sent, "mc.hypixel.net", 25565, 77L, fake, FAR);
        assertTrue(ms >= 20);
        assertArrayEquals(concat(StatusPing.handshake("mc.hypixel.net", 25565), StatusPing.request(), StatusPing.ping(77L)),
                sent.toByteArray());
    }

    private static void expectFailure(byte[] server, long payload) {
        try {
            StatusPing.measure(new ByteArrayInputStream(server), new ByteArrayOutputStream(), "h", 25565, payload, REAL, System.nanoTime() + 5_000_000_000L);
            fail("expected IOException");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void pongThatDoesNotEchoIsRejected() {
        expectFailure(concat(responseFrame("{}"), StatusPing.ping(78L)), 77L);
    }

    @Test
    public void wrongPacketIdsAreRejected() {
        expectFailure(concat(new byte[]{3, 0x05, 1, 'x'}, StatusPing.ping(77L)), 77L);    // response id 5
        expectFailure(concat(responseFrame("{}"), new byte[]{9, 0x00, 0, 0, 0, 0, 0, 0, 0, 77}), 77L); // pong id 0
    }

    @Test
    public void shortPongIsRejected() {
        expectFailure(concat(responseFrame("{}"), new byte[]{5, 0x01, 0, 0, 0, 77}), 77L);
    }

    @Test
    public void statusStringLengthMustMatchTheFrame() {
        expectFailure(concat(new byte[]{3, 0x00, 5, 'x'}, StatusPing.ping(77L)), 77L);
    }

    @Test
    public void zeroAndOversizedFramesAreRejected() {
        expectFailure(new byte[]{0}, 77L);
        byte[] big = concat(varint(StatusPing.MAX_RESPONSE + 1), new byte[]{0});
        expectFailure(big, 77L);
        expectFailure(concat(responseFrame("{}"), varint(StatusPing.MAX_PONG + 1)), 77L);
    }

    @Test
    public void endOfStreamIsRejected() {
        expectFailure(new byte[0], 77L);
        expectFailure(responseFrame("{}"), 77L);
        expectFailure(new byte[]{10, 0, 8}, 77L);
    }

    @Test
    public void deadlinePassedIsRejected() {
        byte[] server = concat(responseFrame("{}"), StatusPing.ping(1L));
        try {
            StatusPing.measure(new ByteArrayInputStream(server), new ByteArrayOutputStream(), "h", 1, 1L,
                    () -> 10L, 5L);
            fail("expected deadline");
        } catch (IOException expected) {
            assertEquals("deadline", expected.getMessage());
        }
    }

    @Test
    public void fifthVarIntByteThatOverflowsIsRejected() throws IOException {
        // 84 80 80 80 10 is 4294967300: outside 32 bits, must not wrap to 4 (code-1 I2)
        byte[] frame = {(byte) 0x84, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x10, 0x00, 0x02, '{', '}'};
        try {
            StatusPing.readFrame(new ByteArrayInputStream(frame), StatusPing.MAX_RESPONSE, REAL, FAR);
            fail("expected overflow");
        } catch (IOException expected) {
            assertEquals("VarInt overflows 32 bits", expected.getMessage());
        }
        // inside a frame body too: a status id that overflows
        try {
            StatusPing.checkResponse(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x10, 0x00});
            fail("expected overflow");
        } catch (IOException expected) {
            assertEquals("VarInt overflows 32 bits", expected.getMessage());
        }
        // the largest legal fifth byte still decodes
        assertEquals(-1, StatusPing.readVarInt(new ByteArrayInputStream(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x0F})));
    }

    /** A stream that hands out one byte per read and moves the fake clock 2.9 s on every read (code-1 I1). */
    private static final class Trickle extends InputStream {
        final byte[] data;
        final long[] clock;
        int pos;

        Trickle(byte[] data, long[] clock) {
            this.data = data;
            this.clock = clock;
        }

        @Override
        public int read() {
            clock[0] += 2_900_000_000L;
            return pos < data.length ? data[pos++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            int x = read();
            if (x < 0) return -1;
            b[off] = (byte) x;
            return 1;
        }
    }

    @Test
    public void everyBlockingReadIsBoundedByTheTimeLeft() {
        final long[] clock = {0};
        java.util.List<Integer> budgets = new java.util.ArrayList<Integer>();
        // a length prefix trickled one continuation byte at a time
        byte[] slow = {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x00};
        try {
            StatusPing.readFrame(new Trickle(slow, clock), StatusPing.MAX_RESPONSE, () -> clock[0], 6_000_000_000L,
                    budgets::add);
            fail("expected deadline");
        } catch (IOException expected) {
            assertEquals("deadline", expected.getMessage());
        }
        assertEquals(java.util.Arrays.asList(6_000, 3_100, 200), budgets);
        assertTrue("stopped before 8.7 s", clock[0] <= 8_700_000_000L);
    }

    @Test
    public void bodyReadsAreBoundedToo() {
        final long[] clock = {0};
        java.util.List<Integer> budgets = new java.util.ArrayList<Integer>();
        byte[] frame = {4, 0, 2, '{', '}'};
        try {
            StatusPing.readFrame(new Trickle(frame, clock), StatusPing.MAX_RESPONSE, () -> clock[0], 6_000_000_000L,
                    budgets::add);
            fail("expected deadline");
        } catch (IOException expected) {
            assertEquals("deadline", expected.getMessage());
        }
        assertEquals(java.util.Arrays.asList(6_000, 3_100, 200), budgets);
    }

    @Test
    public void hostPortParsing() {
        assertHp("mc.hypixel.net", 25565, "mc.hypixel.net");
        assertHp("mc.hypixel.net", 25566, " mc.hypixel.net:25566 ");
        assertHp("mc.hypixel.net", 25565, "mc.hypixel.net:abc");
        assertHp("mc.hypixel.net", 25565, "mc.hypixel.net:70000");
        assertHp("1.2.3.4", 25565, "1.2.3.4");
        assertHp("::1", 25565, "::1");
        assertHp("::1", 25570, "[::1]:25570");
        assertHp("::1", 25565, "[::1]");
        assertNull(StatusPing.hostPort(null));
        assertNull(StatusPing.hostPort("  "));
        assertNull(StatusPing.hostPort(":25565"));
    }

    private static void assertHp(String host, int port, String in) {
        StatusPing.HostPort hp = StatusPing.hostPort(in);
        assertEquals(host, hp.host);
        assertEquals(port, hp.port);
    }

    /** One real exchange over loopback against a fake status server that answers the pong ~30 ms late. */
    @Test(timeout = 10_000)
    public void loopbackExchangeMeasuresTheDelay() throws Exception {
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final AtomicReference<byte[]> handshake = new AtomicReference<byte[]>();
            Thread server = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    DataInputStream in = new DataInputStream(c.getInputStream());
                    OutputStream out = c.getOutputStream();
                    byte[] hs = StatusPing.readFrame(in, 512, REAL, FAR);
                    handshake.set(hs);
                    StatusPing.readFrame(in, 16, REAL, FAR); // request
                    out.write(responseFrame("{\"description\":\"fake\"}"));
                    out.flush();
                    byte[] ping = StatusPing.readFrame(in, 16, REAL, FAR);
                    Thread.sleep(30);
                    ByteArrayOutputStream pong = new ByteArrayOutputStream();
                    StatusPing.writeVarInt(pong, ping.length);
                    pong.write(ping, 0, ping.length);
                    out.write(pong.toByteArray());
                    out.flush();
                } catch (Exception ignored) {
                    // the test fails on the client side
                }
            });
            server.setDaemon(true);
            server.start();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), ss.getLocalPort()), 3_000);
                s.setSoTimeout(3_000);
                InputStream in = s.getInputStream();
                int ms = StatusPing.measure(in, s.getOutputStream(), "play.example.net", 25565, 123L, REAL,
                        System.nanoTime() + 6_000_000_000L);
                assertTrue(ms + " ms", ms >= 25 && ms < 3_000);
            }
            server.join(3_000);
            byte[] want = StatusPing.handshake("play.example.net", 25565);
            assertArrayEquals(Arrays.copyOfRange(want, 1, want.length), handshake.get());
        }
    }
}
