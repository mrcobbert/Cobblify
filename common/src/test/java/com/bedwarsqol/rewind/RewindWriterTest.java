package com.bedwarsqol.rewind;

import com.bedwarsqol.bedwars.BedwarsEventClock;
import com.bedwarsqol.feature.HypixelLocationCodec.Location;
import com.bedwarsqol.feature.SessionChatLine;
import com.bedwarsqol.rewind.RewindGameRules.Command;
import com.bedwarsqol.rewind.RewindGameRules.CommandType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The writer end to end in step mode: a pending run that opens, joins a second segment and closes
 * reads back record for record (A4); a lobby run leaves the folder empty (A6); a close prunes (A5);
 * an unwritable folder or a stream failing mid-game fails only that game (A8, writer side).
 */
public class RewindWriterTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ------------------------------------------------------------------ shared fixture

    /** Settable recorder clock (µs) and wall clock (ms). */
    static final class TestClock implements RewindWriter.Clock {
        long nowUs;
        long wallAtZeroMs;

        TestClock(long nowUs, long wallAtZeroMs) {
            this.nowUs = nowUs;
            this.wallAtZeroMs = wallAtZeroMs;
        }

        @Override
        public long nowUs() {
            return nowUs;
        }

        @Override
        public long wallMs() {
            return wallAtZeroMs + nowUs / 1000;
        }
    }

    static final class NetRec {
        final int segment;
        final long timeUs;
        final byte[] bytes;

        NetRec(int segment, long timeUs, byte[] bytes) {
            this.segment = segment;
            this.timeUs = timeUs;
            this.bytes = bytes;
        }

        @Override
        public String toString() {
            return "Net{seg=" + segment + ", t=" + timeUs + ", id=" + RewindFormat.packetId(bytes, 0, bytes.length)
                    + ", len=" + bytes.length + "}";
        }
    }

    static final class TrackRec {
        final int segment;
        final long timeUs;
        final int tag;
        final byte[] body;

        TrackRec(int segment, long timeUs, int tag, byte[] body) {
            this.segment = segment;
            this.timeUs = timeUs;
            this.tag = tag;
            this.body = body;
        }

        @Override
        public String toString() {
            return "Track{seg=" + segment + ", t=" + timeUs + ", tag=" + tag + ", len=" + body.length + "}";
        }
    }

    /**
     * One recorder: the rules, a writer in step mode on a temp folder, a NET and a TRACK producer.
     * Appends record what was committed so the file can be checked against it.
     */
    static final class Fixture {
        final File dir;
        final TestClock clock;
        final RecordingStore store;
        final RewindWriter writer;
        final RewindGameRules rules = new RewindGameRules();
        final PacketStats.Feed feed = new PacketStats.Feed();
        RecordChunk.Producer net;
        RecordChunk.Producer track;
        final SelfTrackEncoder enc = new SelfTrackEncoder();
        final List<NetRec> netSent = new ArrayList<NetRec>();
        final List<TrackRec> trackSent = new ArrayList<TrackRec>();

        Fixture(File dir, RecordingStore.Locker locker, long startUs) {
            this.dir = dir;
            this.clock = new TestClock(startUs, 1_760_000_000_000L);
            this.store = locker == null ? new RecordingStore(dir) : new RecordingStore(dir, locker);
            this.store.setKeep(10);
            this.writer = new RewindWriter(store, "0.0.0-test", clock, new Random(42));
        }

        void connect(boolean singlePlayer, int chunkCapacity, int maxChunks) {
            submit(rules.onConnect(clock.nowUs, singlePlayer, true));
            net = new RecordChunk.Producer(chunkCapacity, 2, maxChunks, clock.nowUs);
            track = new RecordChunk.Producer(chunkCapacity, 2, maxChunks, clock.nowUs);
            writer.attach(net, track, feed);
        }

        void submit(List<Command> commands) {
            writer.submitAll(commands);
        }

        void advance(long us) {
            clock.nowUs += us;
        }

        /** Netty side of a boundary: the boundary packet opens the segment as its first record. */
        void netBoundary(int segment, byte[] carry, byte[] boundaryPacket) {
            assertTrue(net.startSegment(segment, carry, 0, carry == null ? 0 : carry.length));
            net(boundaryPacket);
        }

        /** Client side of a boundary: track segment, source-0 header, rules. */
        void clientBoundary(int segment, List<byte[]> snapshot) {
            assertTrue(track.startSegment(segment, null, 0, 0));
            enc.resetSegment();
            writer.header(segment, clock.nowUs, snapshot);
            submit(rules.onBoundary(clock.nowUs, segment));
        }

        void net(byte[] packet) {
            assertTrue("net append", net.appendNet(clock.nowUs, packet, 0, packet.length));
            netSent.add(new NetRec(net.segment(), clock.nowUs, packet));
        }

        void trackRecord(int tag, byte[] body, int len) {
            assertTrue("track append", track.appendTrack(clock.nowUs, tag, body, 0, len));
            trackSent.add(new TrackRec(track.segment(), clock.nowUs, tag, Arrays.copyOf(body, len)));
        }

        void tick(double x) {
            int n = enc.tick(x, 64, -3.5, 90f, 10f, 91f, RewindFormat.FLAG_ON_GROUND, 2, -1, 0);
            if (n > 0) {
                trackRecord(RewindFormat.TAG_TICK, enc.buffer(), n);
            }
        }

        void marker(int kind) {
            trackRecord(RewindFormat.TAG_MARKER, enc.buffer(), enc.marker(kind));
        }

        void gameEnd(int result) {
            trackRecord(RewindFormat.TAG_GAME_END, enc.buffer(), enc.gameEnd(result));
        }

        void step() {
            writer.step();
        }
    }

    // ------------------------------------------------------------------ packets (fake values only)

    static byte[] s01(int entityId, int dimension) {
        byte[] b = new byte[]{0x01, 0, 0, 0, 0, 1, (byte) dimension, 2, 16, 7, 'd', 'e', 'f', 'a', 'u', 'l', 't', 0};
        RewindFormat.putInt(b, 1, entityId);
        return b;
    }

    static byte[] s07(int dimension) {
        byte[] b = new byte[]{0x07, 0, 0, 0, 0, 2, 1, 4, 'f', 'l', 'a', 't'};
        RewindFormat.putInt(b, 1, dimension);
        return b;
    }

    static byte[] s47(String header) {
        byte[] s = header.getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[1 + 1 + s.length + 1 + 2];
        b[0] = 0x47;
        b[1] = (byte) s.length;
        System.arraycopy(s, 0, b, 2, s.length);
        b[2 + s.length] = 2;
        b[3 + s.length] = '{';
        b[4 + s.length] = '}';
        return b;
    }

    /** A packet {@code id} with a deterministic body of {@code len} bytes. */
    static byte[] packet(int id, int len, int seed) {
        byte[] b = new byte[1 + len];
        b[0] = (byte) id;
        Random r = new Random(seed);
        for (int i = 1; i < b.length; i++) {
            b[i] = (byte) r.nextInt(256);
        }
        return b;
    }

    /** A chat packet (S02) carrying {@code text}. */
    static byte[] chat(String text) {
        byte[] s = ("{\"text\":\"" + text + "\"}").getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[1 + 1 + s.length + 1];
        b[0] = 0x02;
        b[1] = (byte) s.length;
        System.arraycopy(s, 0, b, 2, s.length);
        b[b.length - 1] = 0;
        return b;
    }

    static List<byte[]> snapshot(int dimension) {
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(s01(77, dimension));
        l.add(packet(0x38, 30, 900 + dimension));
        l.add(packet(0x3B, 12, 901 + dimension));
        return l;
    }

    // ------------------------------------------------------------------ reading back

    static final class FileContents {
        final List<NetRec> net = new ArrayList<NetRec>();
        final List<TrackRec> track = new ArrayList<TrackRec>();
        final List<RecordingReader.Block> blocks = new ArrayList<RecordingReader.Block>();
        final List<int[]> headers = new ArrayList<int[]>(); // {segment, source}
        final List<RecordingReader.HeaderPayload> headerPayloads = new ArrayList<RecordingReader.HeaderPayload>();
        List<RecordingReader.IndexEntry> index;
        RecordingMeta endMeta;
        boolean complete;
        boolean tornTail;
        int indexBlocks;
        int endBlocks;
        int blocksAfterEnd;
    }

    static FileContents read(File cbr) throws IOException {
        FileContents fc = new FileContents();
        RecordingReader r = RecordingReader.open(cbr);
        try {
            RecordingReader.Block b;
            boolean ended = false;
            while ((b = r.next()) != null) {
                fc.blocks.add(b);
                if (ended) {
                    fc.blocksAfterEnd++;
                }
                switch (b.type) {
                    case RewindFormat.BLOCK_NET:
                        for (RecordingReader.NetRecord n : RecordingReader.netRecords(b)) {
                            fc.net.add(new NetRec(b.segment, n.timeUs, n.bytes));
                        }
                        break;
                    case RewindFormat.BLOCK_TRACK:
                        for (RecordingReader.TrackRecord t : RecordingReader.trackRecords(b)) {
                            fc.track.add(new TrackRec(b.segment, t.timeUs, t.tag, t.body));
                        }
                        break;
                    case RewindFormat.BLOCK_HEADER:
                        RecordingReader.HeaderPayload h = RecordingReader.headerPayload(b);
                        fc.headers.add(new int[]{b.segment, h.source});
                        fc.headerPayloads.add(h);
                        break;
                    case RewindFormat.BLOCK_INDEX:
                        fc.indexBlocks++;
                        fc.index = RecordingReader.index(b);
                        break;
                    case RewindFormat.BLOCK_END:
                        fc.endBlocks++;
                        fc.endMeta = RecordingMeta.fromJson(RecordingReader.endJson(b));
                        ended = true;
                        break;
                    default:
                        break;
                }
            }
            fc.complete = r.complete();
            fc.tornTail = r.tornTail();
        } finally {
            r.close();
        }
        return fc;
    }

    static void assertNetEquals(List<NetRec> expected, List<NetRec> actual) {
        assertEquals("net record count " + actual, expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            NetRec e = expected.get(i);
            NetRec a = actual.get(i);
            assertEquals("net segment #" + i, e.segment, a.segment);
            assertEquals("net time #" + i, e.timeUs, a.timeUs);
            assertArrayEquals("net bytes #" + i, e.bytes, a.bytes);
        }
    }

    static void assertTrackEquals(List<TrackRec> expected, List<TrackRec> actual) {
        assertEquals("track record count " + actual, expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            TrackRec e = expected.get(i);
            TrackRec a = actual.get(i);
            assertEquals("track segment #" + i, e.segment, a.segment);
            assertEquals("track time #" + i, e.timeUs, a.timeUs);
            assertEquals("track tag #" + i, e.tag, a.tag);
            assertArrayEquals("track body #" + i, e.body, a.body);
        }
    }

    /** NET records grouped in file order by segment, as R2 would feed them (blocks are per segment). */
    static List<NetRec> netOfSegment(List<NetRec> all, int segment) {
        List<NetRec> out = new ArrayList<NetRec>();
        for (NetRec n : all) {
            if (n.segment == segment) {
                out.add(n);
            }
        }
        return out;
    }

    static List<TrackRec> trackOfSegment(List<TrackRec> all, int segment) {
        List<TrackRec> out = new ArrayList<TrackRec>();
        for (TrackRec t : all) {
            if (t.segment == segment) {
                out.add(t);
            }
        }
        return out;
    }

    static Set<String> names(File dir) {
        Set<String> out = new TreeSet<String>();
        String[] list = dir.list();
        if (list != null) {
            out.addAll(Arrays.asList(list));
        }
        return out;
    }

    static List<String> ids(File dir) {
        Set<String> out = new TreeSet<String>();
        for (String n : names(dir)) {
            String id = PruneRules.idOf(n);
            if (id != null) {
                out.add(id);
            }
        }
        return new ArrayList<String>(out);
    }

    static File onlyCbr(File dir) {
        List<String> ids = ids(dir);
        assertEquals("recordings " + names(dir), 1, ids.size());
        return new File(dir, ids.get(0) + ".cbr");
    }

    static RecordingMeta jsonOf(File cbr) throws IOException {
        File json = new File(cbr.getParentFile(), cbr.getName().replace(".cbr", ".json"));
        assertTrue("json exists " + json, json.isFile());
        RecordingMeta m = RecordingMeta.fromUtf8(Files.readAllBytes(json.toPath()));
        assertNotNull(m);
        return m;
    }

    /** A closed recording written by hand: header, one NET block, INDEX, END and a complete .json. */
    static void writeClosed(File dir, String id, long startedAtMs, boolean starred, boolean keyMarked)
            throws IOException {
        dir.mkdirs();
        RecordingFormatTest.FileBuilder fb = new RecordingFormatTest.FileBuilder();
        byte[] net = new byte[32];
        int p = RewindFormat.putVarInt(net, 0, 5);
        byte[] s01 = s01(1, 0);
        p = RewindFormat.putVarInt(net, p, s01.length);
        System.arraycopy(s01, 0, net, p, s01.length);
        p += s01.length;
        fb.block(RewindFormat.BLOCK_NET, 0, 0, Arrays.copyOf(net, p), true);
        fb.block(RewindFormat.BLOCK_INDEX, 0, 0, BlockCodec.indexPayload(
                Collections.singletonList(new RecordingReader.IndexEntry(RewindFormat.BLOCK_NET, 0, 0, 28))), false);
        RecordingMeta m = new RecordingMeta();
        m.id = id;
        m.complete = true;
        m.startedAtMs = startedAtMs;
        m.starred = starred;
        m.keyMarked = keyMarked;
        fb.block(RewindFormat.BLOCK_END, 0, 0, m.toUtf8(), false);
        Files.write(new File(dir, id + ".cbr").toPath(), fb.bytes());
        Files.write(new File(dir, id + ".json").toPath(), m.toUtf8());
        Files.write(new File(dir, id + ".stats.json").toPath(), "{}".getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ A4: round trip

    @Test
    public void pendingRunOpensJoinsAndClosesWithEveryRecordHeaderMarkerAndMetadata() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 10_000_000L);
        f.connect(false, 512, 64);

        // Segment 0: S01 then a lobby-free Bed Wars pregame; pending while the run is unclassified.
        byte[] h0 = s47("FakeHeaderZero");
        f.advance(1_000);
        f.netBoundary(0, h0, s01(1234, 0));
        f.clientBoundary(0, snapshot(0));
        for (int i = 0; i < 40; i++) {
            f.advance(7_000);
            f.net(packet(0x20 + i % 8, 10 + i * 3 % 50, i));
            if (i % 4 == 0) {
                f.tick(i);
            }
            if (i % 10 == 9) {
                f.step();
            }
        }
        f.submit(f.rules.onLocation(f.clock.nowUs, 0,
                new Location("fakeServer1A", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "FakeMap")));
        f.step();
        assertEquals("nothing on disk while pending", 0, ids(dir).size());
        assertTrue("pending bytes counted", f.writer.pendingBytes() > 0);

        // Game start: the active edge opens the file with segment 0.
        f.advance(500_000);
        List<Command> open = f.rules.tick(f.clock.nowUs, false, true);
        assertEquals(CommandType.OPEN, open.get(0).type);
        f.submit(open);
        trackRecordGameStart(f);
        f.step();
        assertEquals(1, ids(dir).size());
        assertEquals("pending flushed into the file", 0, f.writer.pendingBytes());

        for (int i = 0; i < 30; i++) {
            f.advance(9_000);
            f.net(packet(0x10 + i % 5, 40 + i, 100 + i));
            f.tick(100 + i);
            if (i == 12) {
                f.submit(f.rules.onMarkerKey(f.clock.nowUs));
                f.marker(RewindFormat.MARKER_KEY);
            }
            if (i == 20) {
                f.advance(RewindWriter.SYNC_INTERVAL_US); // a 2 s flush of the live tails
                f.step();
            }
        }
        f.step();

        // Same-server S07 to another dimension: segment 1 joins the open game.
        byte[] h1 = s47("FakeHeaderOne");
        f.advance(3_000);
        f.netBoundary(1, h1, s07(-1));
        f.clientBoundary(1, snapshot(-1));
        f.submit(f.rules.onLocation(f.clock.nowUs, 1,
                new Location("fakeServer1A", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "FakeMap")));
        for (int i = 0; i < 25; i++) {
            f.advance(11_000);
            f.net(packet(0x30 + i % 3, 5 + i * 7 % 90, 200 + i));
            f.tick(300 + i);
        }
        f.submit(f.rules.onGameLine(f.clock.nowUs, SessionChatLine.Kind.FINAL_KILL));
        f.marker(RewindFormat.MARKER_FINAL_KILL);
        f.submit(f.rules.onGameLine(f.clock.nowUs, SessionChatLine.Kind.WIN));
        f.gameEnd(RewindFormat.GAME_END_WIN);
        f.step();
        f.advance(RewindGameRules.RESULT_CLOSE_US);
        List<Command> close = f.rules.tick(f.clock.nowUs, false, false);
        assertEquals(CommandType.CLOSE, close.get(0).type);
        f.submit(close);
        f.step();

        File cbr = onlyCbr(dir);
        FileContents fc = read(cbr);
        assertTrue("complete", fc.complete);
        assertFalse("no torn tail", fc.tornTail);
        assertEquals(1, fc.indexBlocks);
        assertEquals(1, fc.endBlocks);
        assertEquals(RewindFormat.BLOCK_END, fc.blocks.get(fc.blocks.size() - 1).type);
        assertEquals(RewindFormat.BLOCK_INDEX, fc.blocks.get(fc.blocks.size() - 2).type);

        // Every packet and sample, byte for byte with its time, per segment in order.
        for (int seg = 0; seg <= 1; seg++) {
            assertNetEquals(netOfSegment(f.netSent, seg), netOfSegment(fc.net, seg));
            assertTrackEquals(trackOfSegment(f.trackSent, seg), trackOfSegment(fc.track, seg));
        }
        assertEquals(RewindFormat.PACKET_JOIN_GAME, netOfSegment(fc.net, 0).get(0).bytes[0]);
        assertEquals(RewindFormat.PACKET_RESPAWN, netOfSegment(fc.net, 1).get(0).bytes[0]);

        // Both HEADER sources for both segments.
        assertHeader(fc, 0, RewindFormat.SOURCE_CLIENT_SNAPSHOT, snapshot(0));
        assertHeader(fc, 0, RewindFormat.SOURCE_CAPTURE_CARRY, Collections.singletonList(h0));
        assertHeader(fc, 1, RewindFormat.SOURCE_CLIENT_SNAPSHOT, snapshot(-1));
        assertHeader(fc, 1, RewindFormat.SOURCE_CAPTURE_CARRY, Collections.singletonList(h1));

        // INDEX points at every data block.
        int dataBlocks = 0;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.type <= RewindFormat.BLOCK_HEADER) {
                dataBlocks++;
            }
        }
        assertEquals(dataBlocks, fc.index.size());
        for (RecordingReader.IndexEntry e : fc.index) {
            boolean found = false;
            for (RecordingReader.Block b : fc.blocks) {
                found |= b.fileOffset == e.fileOffset && b.type == e.type && b.segment == e.segment;
            }
            assertTrue("index entry names a block at " + e.fileOffset, found);
        }

        // Metadata: END and .json agree.
        RecordingMeta json = jsonOf(cbr);
        RecordingMeta end = fc.endMeta;
        assertNotNull(end);
        for (RecordingMeta m : Arrays.asList(json, end)) {
            assertTrue(m.complete);
            assertFalse(m.recovered);
            assertFalse(m.failed);
            assertEquals("result", m.endedBy);
            assertEquals(RecordingMeta.RESULT_WIN, m.result);
            assertEquals("BEDWARS_EIGHT_ONE", m.mode);
            assertEquals("FakeMap", m.map);
            assertEquals("BEDWARS", m.serverType);
            assertEquals(RecordingMeta.SERVER_HYPIXEL, m.server);
            assertEquals("classified", m.classification);
            assertTrue("key marker keeps it", m.keyMarked);
            assertFalse(m.starred);
            assertEquals(2, m.segments);
            assertEquals(cbr.getName().replace(".cbr", ""), m.id);
            assertEquals(m.endUs - m.gameStartUs, m.lengthUs);
            assertTrue(m.lengthUs > 0);
            assertEquals(2, m.markers.size());
            assertEquals("KEY", m.markers.get(0).kind);
            assertEquals("FINAL_KILL", m.markers.get(1).kind);
            assertTrue(m.rawBytes > 0);
            assertTrue(m.storedBytes > 0);
            assertEquals("0.0.0-test", m.cobblifyVersion);
        }
        assertEquals(json.startedAtMs, end.startedAtMs);
        assertEquals(json.gameStartUs, end.gameStartUs);
        assertEquals(f.clock.wallAtZeroMs + json.gameStartUs / 1000, json.startedAtMs);
        assertTrue(new File(dir, json.id + ".stats.json").isFile());

        // The reader check passes on the writer's file.
        RewindCheck.Summary s = RewindCheck.summarize(cbr);
        assertEquals(s.line(), 0, s.exitCode());
        assertEquals(2, s.segments);
        assertEquals(2, s.segmentsStartingAtBoundary);
    }

    // ------------------------------------------------------------------ format v2 (A1)

    /**
     * A new recording names format 2; its v1 records and every extension record come back byte for byte with their
     * times, and the metadata and stats say format 2 and count each extension tag (numbers only).
     */
    @Test
    public void aNewRecordingIsFormatTwoAndEveryExtensionRecordRoundTripsByteForByte() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.connect(true, 4096, 16);
        f.advance(1_000);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        f.tick(1);
        List<RecordingFormatV2Test.Rec> ext = RecordingFormatV2Test.extRecords(0);
        int i = 0;
        for (RecordingFormatV2Test.Rec r : ext) {
            f.advance(500);
            assertTrue(f.track.appendTrack(f.clock.nowUs, r.tag, r.appended, 0, r.appended.length));
            f.trackSent.add(new TrackRec(f.track.segment(), f.clock.nowUs, r.tag, r.body));
            if (++i % 4 == 0) {
                f.advance(50_000);
                f.tick(1 + i);
                f.net(packet(0x20, 12, i));
            }
        }
        f.step();
        f.advance(3_000_000L);
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();

        File cbr = onlyCbr(dir);
        assertEquals("file header names format 2", 2, RewindFormat.getU16(Files.readAllBytes(cbr.toPath()), 8));
        FileContents fc = read(cbr);
        assertTrue(fc.complete);
        assertFalse(fc.tornTail);
        assertNetEquals(f.netSent, fc.net);
        assertTrackEquals(f.trackSent, fc.track);
        assertEquals(2, jsonOf(cbr).format);
        assertEquals(2, fc.endMeta.format);

        String stats = new String(Files.readAllBytes(new File(dir, jsonOf(cbr).id + ".stats.json").toPath()),
                StandardCharsets.UTF_8);
        com.google.gson.JsonObject so = new com.google.gson.JsonParser().parse(stats).getAsJsonObject();
        assertEquals(2, so.get("format").getAsInt());
        com.google.gson.JsonArray er = so.getAsJsonArray("extRecords");
        assertEquals("one row per extension tag written", ext.size(), er.size());
        for (RecordingFormatV2Test.Rec r : ext) {
            boolean found = false;
            for (com.google.gson.JsonElement e : er) {
                com.google.gson.JsonObject o = e.getAsJsonObject();
                if (o.get("tag").getAsInt() == r.tag) {
                    found = true;
                    assertEquals("count of " + r.tag, 1, o.get("count").getAsLong());
                    assertEquals("body bytes of " + r.tag, r.body.length, o.get("bytes").getAsLong());
                }
            }
            assertTrue("stats row for " + r.tag, found);
        }

        RewindCheck.Summary s = RewindCheck.summarize(cbr);
        assertEquals(2, s.formatVersion);
        for (RecordingFormatV2Test.Rec r : ext) {
            assertEquals(1, s.extCount(r.tag));
        }
        assertTrue(s.line(), s.line().contains(" formatVersion=2"));
        assertTrue(s.line(), s.line().contains(" extTickHead=1"));
    }

    // ------------------------------------------------------------------ code review 1, I5

    /**
     * An active game on one server gets a dimension-changing S07, then the connection drops 1 s later,
     * before a location or the 5 s continuation: the S07 segment's committed records are in the closed file.
     */
    @Test
    public void aDisconnectRightAfterARespawnKeepsTheRespawnSegmentInTheClosedFile() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.connect(false, 4096, 64);
        Location server = new Location("fakeServer5E", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "FakeMap");
        f.advance(1_000);
        f.netBoundary(1, null, s01(55, 0));
        f.clientBoundary(1, snapshot(0));
        f.submit(f.rules.onLocation(f.clock.nowUs, 1, server));
        f.advance(1_000_000L);
        f.submit(f.rules.tick(f.clock.nowUs, false, true));
        assertTrue(f.rules.gameOpen());
        for (int i = 0; i < 50; i++) {
            f.advance(1_900_000L);
            f.net(packet(0x20 + i % 7, 30 + i, i));
            f.tick(i);
            f.submit(f.rules.tick(f.clock.nowUs, false, true));
            if (i % 10 == 9) {
                f.step();
            }
        }
        // ~100 s: S07 to another dimension on the same server, then its packets (all in the live chunk).
        f.advance(1_000_000L);
        f.netBoundary(2, null, s07(-1));
        f.clientBoundary(2, snapshot(-1));
        for (int i = 0; i < 20; i++) {
            f.advance(40_000);
            f.net(packet(0x30 + i % 5, 50 + i, 500 + i));
            f.tick(500 + i);
        }
        f.advance(200_000);
        List<Command> end = f.rules.onDisconnect(f.clock.nowUs, false);
        f.gameEnd(RewindFormat.GAME_END_UNKNOWN);
        f.submit(end);
        f.step();

        File cbr = onlyCbr(dir);
        FileContents fc = read(cbr);
        assertTrue(fc.complete);
        assertEquals(new TreeSet<Integer>(Arrays.asList(1, 2)), segmentsOf(fc));
        List<NetRec> seg2 = netOfSegment(fc.net, 2);
        assertEquals(21, seg2.size());
        assertArrayEquals("the S07 opens segment 2", s07(-1), seg2.get(0).bytes);
        for (int seg = 1; seg <= 2; seg++) {
            assertNetEquals(netOfSegment(f.netSent, seg), netOfSegment(fc.net, seg));
            assertTrackEquals(trackOfSegment(f.trackSent, seg), trackOfSegment(fc.track, seg));
        }
        assertEquals("disconnect", fc.endMeta.endedBy);
        assertEquals(2, fc.endMeta.segments);
        assertEquals(0, f.writer.lateBytes());
    }

    // ------------------------------------------------------------------ code review 3, I2: the writer bounds pending

    /** The rules learn what the writer dropped the way the wiring tells them (Rewind.settle). */
    private static void settleOverflow(Fixture f) {
        f.submit(f.rules.onPendingOverflow(f.clock.nowUs, f.writer.pendingDroppedThrough(f.feed)));
    }

    /**
     * The reviewer's sequence: forty 1 MiB incompressible NET records in segment 1, each handed off and stepped, with
     * no client callback at all. The writer itself keeps pending at or under the cap and writes nothing; the rules then
     * drop the run on the client's next event, and a later game on the same connection still records.
     */
    @Test
    public void pendingNeverPassesTheCapWithoutAClientCallbackAndALaterGameStillRecords() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.connect(false, RewindFormat.CHUNK_CAPACITY, 6);
        f.advance(1_000);
        f.netBoundary(1, null, s01(4100, 0));
        Random r = new Random(1);
        byte[] big = new byte[1 << 20];
        long peak = 0;
        for (int i = 0; i < 40; i++) {
            r.nextBytes(big);
            big[0] = 0x21;
            f.advance(10_000);
            assertTrue(f.net.appendNet(f.clock.nowUs, big, 0, big.length));
            f.net.handOff();
            f.step();
            peak = Math.max(peak, f.writer.pendingBytes());
            assertTrue("pending " + f.writer.pendingBytes() + " after record " + i,
                    f.writer.pendingBytes() <= RewindGameRules.PENDING_MAX_BYTES);
        }
        assertTrue("the cap was approached, so the test measured something: " + peak, peak > 24L * 1024 * 1024);
        assertFalse("nothing on disk", dir.exists() && !ids(dir).isEmpty());
        assertEquals("the writer reports what it dropped", 1, f.writer.pendingDroppedThrough(f.feed));
        assertEquals("not for another connection's feed", 0, f.writer.pendingDroppedThrough(new PacketStats.Feed()));

        // The client resumes: WORLD_LOAD of segment 1, its Bed Wars location, the game starts. Nothing opens.
        f.advance(1_000_000L);
        settleOverflow(f);
        f.clientBoundary(1, snapshot(0));
        settleOverflow(f);
        f.submit(f.rules.onLocation(f.clock.nowUs, 1,
                new Location("fakeServer41A", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "FakeMap")));
        f.submit(f.rules.tick(f.clock.nowUs, true, false));
        f.advance(1_000_000L);
        f.submit(f.rules.tick(f.clock.nowUs, false, true));
        assertFalse(f.rules.gameOpen());
        f.step();
        assertFalse(dir.exists() && !ids(dir).isEmpty());

        // The next game on the connection is recorded whole.
        f.advance(1_000_000L);
        f.netBoundary(2, null, s01(4101, 0));
        f.clientBoundary(2, snapshot(0));
        f.submit(f.rules.onLocation(f.clock.nowUs, 2,
                new Location("fakeServer41B", "BEDWARS", null, "BEDWARS_EIGHT_TWO", "FakeOther")));
        for (int i = 0; i < 20; i++) {
            f.advance(50_000);
            f.net(packet(0x20 + i % 7, 30 + i, i));
            f.tick(i);
        }
        f.submit(f.rules.tick(f.clock.nowUs, true, false));
        f.advance(1_000_000L);
        f.submit(f.rules.tick(f.clock.nowUs, false, true));
        assertTrue(f.rules.gameOpen());
        f.advance(100_000);
        f.net(packet(0x22, 40, 77));
        List<Command> end = f.rules.onDisconnect(f.clock.nowUs, false);
        f.gameEnd(RewindFormat.GAME_END_UNKNOWN);
        f.submit(end);
        f.step();
        FileContents fc = read(onlyCbr(dir));
        assertTrue(fc.complete);
        assertEquals(Collections.singleton(2), segmentsOf(fc));
        assertNetEquals(netOfSegment(f.netSent, 2), netOfSegment(fc.net, 2));
        assertEquals(0, f.writer.pendingBytes());
    }

    /** A dropped segment never comes back: an OPEN that raced the drop fails its game instead of a headless file. */
    @Test
    public void anOpenOfASegmentTheWriterDroppedAtTheCapFailsThatGame() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.connect(false, RewindFormat.CHUNK_CAPACITY, 6);
        f.advance(1_000);
        f.netBoundary(1, null, s01(4200, 0));
        f.clientBoundary(1, snapshot(0));
        f.submit(f.rules.onLocation(f.clock.nowUs, 1,
                new Location("fakeServer42A", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "FakeMap")));
        f.submit(f.rules.tick(f.clock.nowUs, true, false));
        Random r = new Random(2);
        byte[] big = new byte[1 << 20];
        for (int i = 0; i < 34; i++) {
            r.nextBytes(big);
            big[0] = 0x21;
            f.advance(10_000);
            assertTrue(f.net.appendNet(f.clock.nowUs, big, 0, big.length));
            f.net.handOff();
            f.step();                                                       // the writer drops it at the cap
        }
        f.advance(1_000_000L);
        List<Command> open = f.rules.tick(f.clock.nowUs, false, true);   // the client decided before it learned
        assertEquals(CommandType.OPEN, open.get(0).type);
        f.submit(open);                                                     // the writer sees the OPEN after the drop
        f.step();
        assertEquals(1, f.writer.pendingDroppedThrough(f.feed));
        long failed = f.writer.pollFailedGame();
        assertEquals("the game whose start was dropped is failed", open.get(0).gameId, failed);
    }

    static Set<Integer> segmentsOf(FileContents fc) {
        Set<Integer> out = new TreeSet<Integer>();
        for (RecordingReader.Block b : fc.blocks) {
            if (b.type <= RewindFormat.BLOCK_HEADER) {
                out.add(b.segment);
            }
        }
        return out;
    }

    private static void trackRecordGameStart(Fixture f) {
        f.trackRecord(RewindFormat.TAG_GAME_START, new byte[]{0}, 1); // backUs 0: started at the active edge
    }

    private static void assertHeader(FileContents fc, int segment, int source, List<byte[]> packets) {
        int found = 0;
        for (int i = 0; i < fc.headers.size(); i++) {
            int[] h = fc.headers.get(i);
            if (h[0] == segment && h[1] == source) {
                found++;
                List<byte[]> got = fc.headerPayloads.get(i).packets;
                assertEquals(packets.size(), got.size());
                for (int k = 0; k < packets.size(); k++) {
                    assertArrayEquals(packets.get(k), got.get(k));
                }
            }
        }
        assertEquals("one HEADER source " + source + " for segment " + segment, 1, found);
    }

    // ------------------------------------------------------------------ A6: lobby leaves nothing

    @Test
    public void lobbyRunLeavesTheFolderEmpty() {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 5_000_000L);
        f.connect(false, 256, 64);
        f.advance(1_000);
        f.netBoundary(0, null, s01(5, 0));
        f.clientBoundary(0, snapshot(0));
        f.submit(f.rules.onLocation(f.clock.nowUs, 0, new Location("fakeLobby3", "MAIN", "fakeLobby3", null, null)));
        for (int i = 0; i < 60; i++) {
            f.advance(100_000);
            f.net(packet(0x02, 40, i));
            f.tick(i);
            List<Command> c = f.rules.tick(f.clock.nowUs, false, false);
            f.submit(c);
            f.step();
        }
        f.advance(RewindWriter.SYNC_INTERVAL_US);
        f.step();
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        assertEquals("no file for a lobby: " + names(dir), 0, names(dir).size());
        assertEquals(0, f.writer.pendingBytes());
    }

    /**
     * Code review 1, I4 end to end: the reviewer's timings (connect 0; boundary 1 s; Bed Wars sidebar by 12 s; a
     * REPLAY location at 13 s; disconnect 90 s). The sidebar opens a file; the late REPLAY location discards it:
     * nothing of the replay viewer visit is left on disk.
     */
    @Test
    public void aLateReplayLocationLeavesNoFile() {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 0L);
        f.connect(false, 256, 64);
        f.advance(1_000_000L);
        f.netBoundary(1, null, s01(5, 0));
        f.clientBoundary(1, snapshot(0));
        int i = 0;
        boolean located = false;
        boolean sawFile = false;
        while (f.clock.nowUs < 90_000_000L) {
            f.advance(100_000L);
            f.net(packet(0x02, 40, i));
            f.tick(i++);
            if (!located && f.clock.nowUs >= 13_000_000L) {
                located = true;
                sawFile = !names(dir).isEmpty();
                f.submit(f.rules.onLocation(f.clock.nowUs, 1,
                        new Location("fakeReplay8", "REPLAY", null, "BEDWARS_EIGHT_ONE", "Fakeland")));
            }
            f.submit(f.rules.tick(f.clock.nowUs, false, f.clock.nowUs >= 12_000_000L));
            f.step();
        }
        f.advance(RewindWriter.SYNC_INTERVAL_US);
        f.step();
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        assertTrue("the sidebar opened a file before the location", sawFile);
        assertEquals("no file for a replay-viewer visit: " + names(dir), 0, names(dir).size());
        assertEquals(0, f.writer.pendingBytes());
    }

    /**
     * Code review 2, I1 end to end, the reviewer's timings: connect 0; segment 1 at 1 s; the Bed Wars sidebar opens a
     * file by 12 s; a world boundary (segment 2) inside the replay viewer at 12.5 s; the first location, for segment 2,
     * at 13 s says REPLAY; disconnect at 90 s. Nothing of the replay viewer visit is left on disk.
     */
    @Test
    public void aReplayLocationAfterACandidateBoundaryLeavesNoFile() {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 0L);
        f.connect(false, 256, 64);
        f.advance(1_000_000L);
        f.netBoundary(1, null, s01(5, 0));
        f.clientBoundary(1, snapshot(0));
        int i = 0;
        boolean switched = false;
        boolean located = false;
        boolean sawFile = false;
        while (f.clock.nowUs < 90_000_000L) {
            f.advance(100_000L);
            if (!switched && f.clock.nowUs >= 12_500_000L) {
                switched = true;
                sawFile = !names(dir).isEmpty();
                f.netBoundary(2, null, s07(1));
                f.clientBoundary(2, snapshot(1));
            }
            f.net(packet(0x02, 40, i));
            f.tick(i++);
            if (!located && f.clock.nowUs >= 13_000_000L) {
                located = true;
                f.submit(f.rules.onLocation(f.clock.nowUs, 2,
                        new Location("fakeReplay8", "REPLAY", null, "BEDWARS_EIGHT_ONE", "Fakeland")));
            }
            f.submit(f.rules.tick(f.clock.nowUs, false, f.clock.nowUs >= 12_000_000L));
            f.step();
        }
        f.advance(RewindWriter.SYNC_INTERVAL_US);
        f.step();
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        assertTrue("the sidebar opened a file before the boundary", sawFile);
        assertEquals("no file for a replay-viewer visit: " + names(dir), 0, names(dir).size());
        assertEquals(0, f.writer.pendingBytes());
    }

    // ------------------------------------------------------------------ A5: close prunes

    @Test
    public void closeRunsPruningAndKeepsStarredAndKeyMarked() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        List<String> old = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            String id = String.format("201901%02d-120000-%04x", i + 1, i);
            writeClosed(dir, id, 1_546_300_000_000L + i * 86_400_000L, false, false);
            old.add(id);
        }
        writeClosed(dir, "20180101-120000-aaaa", 1_514_800_000_000L, true, false);
        writeClosed(dir, "20180102-120000-bbbb", 1_514_900_000_000L, false, true);
        File unrelated = new File(dir, "notes.txt");
        Files.write(unrelated.toPath(), "keep".getBytes(StandardCharsets.UTF_8));
        // Links named like the oldest closed recording, pointing outside: never followed, never deleted.
        File outside = tmp.newFolder("outside");
        writeClosed(outside, "20170101-120000-cccc", 1_483_000_000_000L, false, false);
        List<File> links = new ArrayList<File>();
        for (String n : PruneRules.fileNames("20170101-120000-cccc")) {
            File link = new File(dir, n);
            Files.createSymbolicLink(link.toPath(), new File(outside, n).toPath());
            links.add(link);
        }

        Fixture f = new Fixture(dir, null, 7_000_000L);
        f.connect(true, 256, 16);
        f.advance(1_000);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        f.tick(1);
        f.step();
        f.advance(2_000_000L);
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();

        List<String> left = ids(dir);
        assertFalse("oldest unmarked pruned", left.contains(old.get(0)));
        for (int i = 1; i < 10; i++) {
            assertTrue(left.contains(old.get(i)));
        }
        assertTrue("starred kept", left.contains("20180101-120000-aaaa"));
        assertTrue("key-marked kept", left.contains("20180102-120000-bbbb"));
        assertEquals("9 old + new + starred + key-marked + the linked id", 13, left.size());
        assertTrue(unrelated.isFile());
        for (File link : links) {
            assertTrue("link kept " + link, Files.isSymbolicLink(link.toPath()));
        }
        for (String n : PruneRules.fileNames("20170101-120000-cccc")) {
            assertTrue("link target intact " + n, new File(outside, n).isFile());
        }
        for (String n : PruneRules.fileNames(old.get(0))) {
            assertFalse(new File(dir, n).exists());
        }
        assertEquals(1, f.writer.pruned());
    }

    // ------------------------------------------------------------------ A8: writer failures

    @Test
    public void unwritableFolderFailsTheGameAndThrowsNothing() throws IOException {
        File notADir = tmp.newFile("plain-file");
        File dir = new File(notADir, "rewind");
        Fixture f = new Fixture(dir, null, 3_000_000L);
        f.connect(true, 256, 16);
        f.advance(1_000);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        for (int i = 0; i < 20; i++) {
            f.advance(10_000);
            f.net(packet(0x15, 30, i));
            f.tick(i);
            f.step();
        }
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        assertEquals(1, f.writer.gameFailures());
        assertNotNull(f.writer.lastFailure());
        assertFalse(dir.exists());
        // The writer keeps working for the next game: still nothing thrown, chunks still released.
        f.connect(true, 256, 16);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        for (int i = 0; i < 40; i++) {
            f.advance(10_000);
            f.net(packet(0x15, 30, i)); // asserts the producer never runs out of chunks
            f.step();
        }
        assertEquals("the next game fails on its own", 2, f.writer.gameFailures());
        assertEquals("nothing held for a failed game", 0, f.writer.pendingBytes());
    }

    @Test
    public void streamFailingMidGameKeepsAReadablePrefixAndThrowsNothing() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        final long[] budget = {6_000};
        RecordingStore.Locker failing = new RecordingStore.Locker() {
            @Override
            public RecordingStore.Handle open(File cbr, boolean create) throws IOException {
                final RecordingStore.Handle real = RecordingStore.FILE_LOCKS.open(cbr, create);
                if (real == null) {
                    return null;
                }
                return new RecordingStore.Handle() {
                    @Override
                    public long size() throws IOException {
                        return real.size();
                    }

                    @Override
                    public int read(long position, byte[] dst, int off, int len) throws IOException {
                        return real.read(position, dst, off, len);
                    }

                    @Override
                    public void write(long position, byte[] src, int off, int len) throws IOException {
                        if (len > budget[0]) {
                            // a torn write: part of the block lands, then the disk is full
                            int part = (int) Math.max(0, budget[0]);
                            real.write(position, src, off, part / 2);
                            budget[0] = -1;
                            throw new IOException("No space left on device (test)");
                        }
                        budget[0] -= len;
                        real.write(position, src, off, len);
                    }

                    @Override
                    public void truncate(long size) throws IOException {
                        real.truncate(size);
                    }

                    @Override
                    public void force() throws IOException {
                        if (budget[0] < 0) {
                            throw new IOException("fsync failed (test)");
                        }
                        real.force();
                    }

                    @Override
                    public void close() throws IOException {
                        real.close();
                    }
                };
            }
        };
        Fixture f = new Fixture(dir, failing, 4_000_000L);
        f.connect(true, 1024, 64);
        f.advance(1_000);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        f.step();
        for (int i = 0; i < 400; i++) {
            f.advance(5_000);
            f.net(packet(0x22, 60 + i % 40, i));
            f.tick(i);
            if (i % 5 == 4) {
                f.step();
            }
        }
        f.step();
        assertEquals("the disk error failed the game", 1, f.writer.gameFailures());
        long failedGame;
        while ((failedGame = f.writer.pollFailedGame()) >= 0) {
            f.submit(f.rules.onWriterFailure(f.clock.nowUs, failedGame));
        }
        f.step();

        File cbr = onlyCbr(dir);
        FileContents fc = read(cbr);
        assertFalse("never finalized past the failure", fc.complete);
        assertTrue("prefix holds packets", fc.net.size() > 0);
        assertTrue("prefix is shorter than what was sent", fc.net.size() < f.netSent.size());
        // The prefix is exactly the first records sent, in order, byte for byte.
        assertNetEquals(f.netSent.subList(0, fc.net.size()), fc.net);
        RecordingMeta m = jsonOf(cbr);
        assertTrue(m.failed);
        assertFalse(m.complete);
    }

    // ------------------------------------------------------------------ code review 2, I6: a long idle

    /** A single-player game idle for 75 minutes: every NET and TRACK time in the file is exact. */
    @Test
    public void aSeventyFiveMinuteIdleKeepsEveryRecordTimeExact() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 2_000_000L);
        f.connect(true, 4096, 16);
        f.advance(1_000);
        f.netBoundary(1, null, s01(9, 0));
        f.clientBoundary(1, snapshot(0));
        for (int i = 0; i < 5; i++) {
            f.advance(50_000);
            f.net(packet(0x15, 20, i));
            f.tick(i);
        }
        f.step();
        f.advance(75L * 60 * 1_000_000);                                     // paused, nothing changes
        for (int i = 0; i < 5; i++) {
            f.net(packet(0x16, 20, 10 + i));
            f.tick(100 + i);
            f.advance(50_000);
            f.step();
        }
        f.advance(RewindWriter.SYNC_INTERVAL_US);
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        FileContents fc = read(onlyCbr(dir));
        assertTrue(fc.complete);
        assertNetEquals(f.netSent, fc.net);
        assertTrackEquals(f.trackSent, fc.track);
    }

    // ------------------------------------------------------------------ a return to the left game (rejoin, Phase 2)

    /** The game that is left and returned to (a mode whose event offsets were measured). */
    static final Location GAME = new Location("fakeServer7R", "BEDWARS", null, "BEDWARS_EIGHT_TWO", "FakePort");
    static final Location LOBBY = new Location("fakeLobby7", "MAIN", "fakeLobby7", null, null);

    /**
     * Drives one game through the rules with the sidebar's clock (Diamond II counting down to {@link #due}): part 1 on
     * a first connection (segment 1), a disconnect, then a new connection with a lobby (segment 1) and the game server
     * again (segment 2), whose OPEN asks to resume part 1. Every OPEN gets its GAME_START record as the wiring writes
     * it; every play tick writes a NET packet, a TICK and a TICK_HEAD.
     */
    static final class Rejoin {
        final Fixture f;
        final ExtCodec ext = new ExtCodec();
        final List<Command> opens = new ArrayList<Command>();
        long due;
        File first;
        String firstId;
        /** netSent/trackSent sizes when part 1 ended and when the return's segment 2 began. */
        int netPartOne;
        int netReturn;
        int trackReturn;
        long closeUs;
        long boundaryUs;
        int seq;

        Rejoin(Fixture f) {
            this.f = f;
        }

        Command firstOpen() {
            return opens.get(0);
        }

        Command returnOpen() {
            return opens.size() > 1 ? opens.get(1) : null;
        }

        BedwarsEventClock.Reading reading() {
            return new BedwarsEventClock.Reading("Diamond II", (int) ((due - f.clock.nowUs) / 1_000_000L));
        }

        void take(List<Command> cs) {
            f.submit(cs);
            for (Command c : cs) {
                if (c.type == CommandType.OPEN) {
                    opens.add(c);
                    byte[] b = new byte[10];
                    int n = RewindFormat.putVarLong(b, 0, f.clock.nowUs - c.timeUs);
                    f.trackRecord(RewindFormat.TAG_GAME_START, b, n);
                }
            }
        }

        void tickHead() {
            f.trackRecord(RewindFormat.TAG_TICK_HEAD, ext.buffer(), ext.tickHead(1));
        }

        /** One 50 ms tick of a running game. */
        void play() {
            f.advance(50_000);
            int i = seq++;
            f.net(packet(0x20 + i % 7, 20 + i % 30, i));
            f.tick(i);
            tickHead();
            take(f.rules.tick(f.clock.nowUs, false, true, reading()));
            if (i % 5 == 4) {
                f.step();
            }
        }

        /** Part 1: waiting room, the game starts, {@code ticks} ticks of play (KEY and BED_BROKEN in it), disconnect. */
        void playAndLeave(int ticks) {
            f.connect(false, 1024, 64);
            f.advance(1_000_000L);
            f.netBoundary(1, null, s01(71, 0));
            f.clientBoundary(1, snapshot(0));
            f.submit(f.rules.onLocation(f.clock.nowUs, 1, GAME));
            for (int i = 0; i < 10; i++) {
                f.advance(500_000L);
                f.net(packet(0x02, 30, 1000 + i));
                f.tick(1000 + i);
                take(f.rules.tick(f.clock.nowUs, true, false));
            }
            due = f.clock.nowUs + 360_000_000L;
            for (int i = 0; i < ticks; i++) {
                play();
                if (i == ticks / 3) {
                    f.submit(f.rules.onMarkerKey(f.clock.nowUs));
                    f.marker(RewindFormat.MARKER_KEY);
                }
                if (i == ticks / 2) {
                    f.marker(RewindFormat.MARKER_BED_BROKEN);
                }
            }
            assertEquals("part 1 opened", 1, opens.size());
            f.advance(50_000);
            List<Command> end = f.rules.onDisconnect(f.clock.nowUs, false);
            f.gameEnd(RewindFormat.GAME_END_UNKNOWN);
            f.submit(end);
            f.step();
            closeUs = f.clock.nowUs;
            netPartOne = f.netSent.size();
            first = onlyCbr(f.dir);
            firstId = first.getName().replace(".cbr", "");
        }

        /** A new connection {@code awayUs} later: a lobby world for 5 s, its last NET and TICK at the next boundary. */
        void reconnect(long awayUs) {
            f.advance(awayUs);
            f.connect(false, 1024, 64);
            f.advance(1_000_000L);
            f.netBoundary(1, null, s01(72, 0));
            f.clientBoundary(1, snapshot(0));
            f.submit(f.rules.onLocation(f.clock.nowUs, 1, LOBBY));
            for (int i = 0; i < 10; i++) {
                f.advance(500_000L);
                f.net(packet(0x02, 30, 2000 + i));
                f.tick(2000 + i);
                f.submit(f.rules.tick(f.clock.nowUs, false, false));
            }
            f.step();
        }

        /** The game server's world (segment 2) at once after the lobby's last records; play until the return OPENs. */
        void enterGame() {
            boundaryUs = f.clock.nowUs;
            netReturn = f.netSent.size();
            trackReturn = f.trackSent.size();
            f.netBoundary(2, null, s01(73, 0));
            f.clientBoundary(2, snapshot(0));
            f.submit(f.rules.onLocation(f.clock.nowUs, 2, GAME));
            for (int i = 0; returnOpen() == null; i++) {
                assertTrue("the return opens", i < 400);
                play();
            }
            assertEquals("the rules ask to resume part 1", firstOpen().gameId, returnOpen().resumeOf);
        }

        /** A win in the returning part, then the close after the result delay. */
        void winAndClose() {
            f.submit(f.rules.onGameLine(f.clock.nowUs, SessionChatLine.Kind.WIN));
            f.gameEnd(RewindFormat.GAME_END_WIN);
            f.step();
            f.advance(RewindGameRules.RESULT_CLOSE_US);
            List<Command> close = f.rules.tick(f.clock.nowUs, false, false);
            assertEquals(CommandType.CLOSE, close.get(0).type);
            f.submit(close);
            f.step();
        }

        /** The whole return: reconnect, enter, {@code ticks} ticks of play (FINAL_KILL in it), win, close. */
        void returnAndFinish(int ticks) {
            reconnect(30_000_000L);
            enterGame();
            for (int i = 0; i < ticks; i++) {
                play();
                if (i == ticks / 2) {
                    f.marker(RewindFormat.MARKER_FINAL_KILL);
                }
            }
            winAndClose();
        }
    }

    /** The first part's floor: the later of its {@code .json} endUs and its last record time. */
    static long floorOf(File cbr) throws IOException {
        FileContents fc = read(cbr);
        long last = jsonOf(cbr).endUs;
        for (NetRec n : fc.net) {
            last = Math.max(last, n.timeUs);
        }
        for (TrackRec t : fc.track) {
            last = Math.max(last, t.timeUs);
        }
        return last;
    }

    static void assertTimesAndSegmentsOnlyIncrease(FileContents fc) {
        long lastNet = Long.MIN_VALUE;
        for (NetRec n : fc.net) {
            assertTrue("NET times increase: " + n, n.timeUs >= lastNet);
            lastNet = n.timeUs;
        }
        long lastTrack = Long.MIN_VALUE;
        for (TrackRec t : fc.track) {
            assertTrue("TRACK times increase: " + t, t.timeUs >= lastTrack);
            lastTrack = t.timeUs;
        }
        int lastSeg = Integer.MIN_VALUE;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.type <= RewindFormat.BLOCK_HEADER) {
                assertTrue("segments increase", b.segment >= lastSeg);
                lastSeg = b.segment;
            }
        }
    }

    /** A3: one file; times and segments only increase; the return continues at the first part's end, record for record. */
    @Test
    public void aReturnToTheLeftGameContinuesItsFileWithNoGap() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(200);
        byte[] partOne = Files.readAllBytes(r.first.toPath());
        List<RecordingReader.Block> oneBlocks = read(r.first).blocks;
        int cut = (int) oneBlocks.get(oneBlocks.size() - 2).fileOffset;   // part 1's INDEX
        long floor = floorOf(r.first);
        r.returnAndFinish(100);

        assertEquals("one recording: " + names(dir), Collections.singletonList(r.firstId), ids(dir));
        FileContents fc = read(r.first);
        assertTrue(fc.complete);
        assertFalse(fc.tornTail);
        assertEquals(1, fc.indexBlocks);
        assertEquals(1, fc.endBlocks);
        assertEquals(RewindFormat.BLOCK_END, fc.blocks.get(fc.blocks.size() - 1).type);
        assertEquals(new TreeSet<Integer>(Arrays.asList(1, 2)), segmentsOf(fc));
        assertTimesAndSegmentsOnlyIncrease(fc);

        // Part 1's data blocks are the bytes they were; only its INDEX + END tail was replaced.
        byte[] now = Files.readAllBytes(r.first.toPath());
        assertArrayEquals("part 1 kept byte for byte", Arrays.copyOf(partOne, cut), Arrays.copyOf(now, cut));

        // Part 1 record for record at its own times; the return shifted onto the floor, renumbered to segment 2.
        long shift = r.boundaryUs - floor;
        List<NetRec> netOne = netOfSegment(fc.net, 1);
        assertNetEquals(f.netSent.subList(0, r.netPartOne), netOne);
        List<NetRec> want = new ArrayList<NetRec>();
        for (NetRec n : f.netSent.subList(r.netReturn, f.netSent.size())) {
            want.add(new NetRec(2, n.timeUs - shift, n.bytes));
        }
        assertNetEquals(want, netOfSegment(fc.net, 2));
        assertEquals("the first returning record is at the first part's end", floor,
                netOfSegment(fc.net, 2).get(0).timeUs);
        assertEquals(RewindFormat.PACKET_JOIN_GAME, netOfSegment(fc.net, 2).get(0).bytes[0]);
        long minReturn = Long.MAX_VALUE;
        for (TrackRec t : trackOfSegment(fc.track, 2)) {
            minReturn = Math.min(minReturn, t.timeUs);
        }
        assertTrue("no returning TRACK record before the floor", minReturn >= floor);
        assertHeader(fc, 2, RewindFormat.SOURCE_CLIENT_SNAPSHOT, snapshot(0));

        // INDEX equals the data blocks, renumbered and shifted as written.
        int k = 0;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.type <= RewindFormat.BLOCK_HEADER) {
                RecordingReader.IndexEntry e = fc.index.get(k++);
                assertEquals(b.type, e.type);
                assertEquals(b.segment, e.segment);
                assertEquals(b.firstTimeUs, e.timeUs);
                assertEquals(b.fileOffset, e.fileOffset);
            }
        }
        assertEquals(k, fc.index.size());
        RewindCheck.Summary s = RewindCheck.summarize(r.first);
        assertEquals(s.line(), 0, s.exitCode());
        assertEquals(0, f.writer.gameFailures());
    }

    /**
     * Amendment 1: both producers idle for 7 s before the returning boundary, so the segment's first NET and TRACK
     * blocks (and the capture-carry HEADER) take a base 7 s before their first record. The first returning record is
     * still exactly at the first part's end, every returning record keeps its time relative to the others, and the file
     * validates and loads.
     */
    @Test
    public void idleProducersBeforeTheReturnLeaveNoGapAtTheJoin() throws Exception {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(150);
        long floor = floorOf(r.first);
        r.reconnect(30_000_000L);
        f.advance(7_000_000L);                                // nothing recorded: the lobby segment is idle
        f.step();
        r.enterGame();
        for (int i = 0; i < 80; i++) {
            r.play();
        }
        r.winAndClose();

        assertEquals("one recording", 1, ids(dir).size());
        assertEquals(0, f.writer.gameFailures());
        FileContents fc = read(r.first);
        assertTrue(fc.complete);
        assertFalse(fc.tornTail);
        assertTimesAndSegmentsOnlyIncrease(fc);
        long shift = r.boundaryUs - floor;
        List<NetRec> want = new ArrayList<NetRec>();
        for (NetRec n : f.netSent.subList(r.netReturn, f.netSent.size())) {
            want.add(new NetRec(2, n.timeUs - shift, n.bytes));
        }
        assertNetEquals(want, netOfSegment(fc.net, 2));
        assertEquals("the first returning record is at the first part's end", floor,
                netOfSegment(fc.net, 2).get(0).timeUs);
        List<TrackRec> track = trackOfSegment(fc.track, 2);
        List<TrackRec> sent = f.trackSent.subList(r.trackReturn, f.trackSent.size());
        assertEquals(sent.size(), track.size());
        for (int i = 0; i < sent.size(); i++) {
            assertEquals("track time #" + i, sent.get(i).timeUs - shift, track.get(i).timeUs);
            assertEquals(sent.get(i).tag, track.get(i).tag);
        }
        for (RecordingReader.Block b : fc.blocks) {
            if (b.segment == 2) {
                assertTrue("no returning block before the floor", b.firstTimeUs >= floor);
            }
        }
        assertHeader(fc, 2, RewindFormat.SOURCE_CLIENT_SNAPSHOT, snapshot(0));
        assertEquals("raw bytes are what the blocks hold", rawOf(fc), jsonOf(r.first).rawBytes);
        assertEquals(r.first.length() - fc.blocks.get(fc.blocks.size() - 1).storedLength
                - RewindFormat.BLOCK_HEADER_LENGTH, jsonOf(r.first).storedBytes);
        RewindCheck.Summary s = RewindCheck.summarize(r.first);
        assertEquals(s.line(), 0, s.exitCode());
        com.bedwarsqol.rewind.watch.LoadedRecording lr = com.bedwarsqol.rewind.watch.LoadedRecording.load(r.first,
                new File(dir, r.firstId + ".json"));
        assertEquals(null, lr.problem());
        assertEquals(2, lr.segments().size());
        assertEquals(floor, lr.segments().get(1).firstNetTimeUs());
        lr.close();
    }

    static long rawOf(FileContents fc) {
        long raw = 0;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.type <= RewindFormat.BLOCK_HEADER) {
                raw += b.rawLength;
            }
        }
        return raw;
    }

    /**
     * Round 2 B1: the return's HEADER is delivered before an earlier-timed NET block of its segment, and that NET
     * block's first record has a nonzero dtUs. No returning record lands before the first part's end.
     */
    @Test
    public void theShiftAnchorsOnTheEarliestReturningBlockWhateverItsDeliveryOrder() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(100);
        long floor = floorOf(r.first);
        r.reconnect(30_000_000L);
        // Lobby: its last NET record now, its last TICK 10 ms later.
        f.advance(10_000);
        f.tick(5000);
        // The client boundary first (its HEADER is queued at once), the S01 on Netty 50 ms later.
        f.advance(20_000);
        f.clientBoundary(2, snapshot(0));
        f.advance(30_000);
        r.netReturn = f.netSent.size();
        assertTrue(f.net.startSegment(2, null, 0, 0));   // the NET chunk starts at the lobby's last NET record
        f.net(s01(73, 0));
        f.submit(f.rules.onLocation(f.clock.nowUs, 2, GAME));
        for (int i = 0; r.returnOpen() == null; i++) {
            assertTrue(i < 400);
            r.play();
        }
        for (int i = 0; i < 60; i++) {
            r.play();
        }
        r.winAndClose();

        assertEquals("one recording", 1, ids(dir).size());
        assertEquals(0, f.writer.gameFailures());
        FileContents fc = read(r.first);
        assertTrue(fc.complete);
        assertTimesAndSegmentsOnlyIncrease(fc);
        RecordingReader.Block firstNet = null;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.segment == 2) {
                assertTrue("no returning block before the floor", b.firstTimeUs >= floor);
                if (firstNet == null && b.type == RewindFormat.BLOCK_NET) {
                    firstNet = b;
                }
            }
        }
        assertNotNull(firstNet);
        // Amendment 1: the anchor is the return's earliest event, the client boundary's HEADER (queued first, 30 ms
        // before the S01); the NET block, based on the lobby's last record, was rebased to its S01 with dtUs 0.
        int snapshots = 0;
        for (RecordingReader.Block b : fc.blocks) {
            if (b.segment == 2 && b.type == RewindFormat.BLOCK_HEADER
                    && RecordingReader.headerPayload(b).source == RewindFormat.SOURCE_CLIENT_SNAPSHOT) {
                assertEquals("the client boundary sits at the floor", floor, b.firstTimeUs);
                snapshots++;
            }
        }
        assertEquals(1, snapshots);
        assertEquals("the S01 keeps its 30 ms after the boundary", floor + 30_000L,
                RecordingReader.netRecords(firstNet).get(0).timeUs);
        assertEquals("rebased onto its first record", RecordingReader.netRecords(firstNet).get(0).timeUs,
                firstNet.firstTimeUs);
        for (NetRec n : netOfSegment(fc.net, 2)) {
            assertTrue(n.timeUs >= floor);
        }
        for (TrackRec t : trackOfSegment(fc.track, 2)) {
            assertTrue(t.timeUs >= floor);
        }
        assertEquals(f.netSent.size() - r.netReturn, netOfSegment(fc.net, 2).size());
    }

    /** A5: between leaving and returning, the first part is a finished recording exactly as today. */
    @Test
    public void betweenLeavingAndReturningTheFirstPartIsAFinishedRecording() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(100);
        r.reconnect(30_000_000L);                         // the lobby of the new connection: nothing reopened yet
        FileContents fc = read(r.first);
        assertTrue(fc.complete);
        assertFalse(fc.tornTail);
        assertEquals(1, fc.endBlocks);
        assertEquals(RewindFormat.BLOCK_END, fc.blocks.get(fc.blocks.size() - 1).type);
        RecordingMeta json = jsonOf(r.first);
        assertTrue(json.complete);
        assertFalse(json.failed);
        assertEquals("disconnect", json.endedBy);
        assertEquals(0, json.resumes());
        assertFalse("no resumes key before a return", new String(Files.readAllBytes(
                new File(dir, r.firstId + ".json").toPath()), StandardCharsets.UTF_8).contains("resumes"));
        assertFalse(f.store.isOpenHere(r.firstId));
        RewindCheck.Summary s = RewindCheck.summarize(r.first);
        assertEquals(s.line(), 0, s.exitCode());
        r.enterGame();
        f.step();
        assertFalse("reopened once the return opens", jsonOf(r.first).complete);
        assertEquals(1, jsonOf(r.first).resumes());
    }

    /**
     * A8: a star set between the close and the return survives, as do the key mark and part 1's markers; the
     * return's markers sit at their shifted times; lengthUs is the played time; resumes is 1; part 1's GAME_END
     * stays in the file and the result is the return's win.
     */
    @Test
    public void starKeyMarkAndMarkersSurviveAndTheLengthIsThePlayedTime() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(200);
        RecordingMeta one = jsonOf(r.first);
        long floor = floorOf(r.first);
        assertEquals(2, one.markers.size());
        assertTrue(new com.bedwarsqol.rewind.watch.RecordingLibrary(f.store).setStarred(r.firstId, true));
        r.reconnect(30_000_000L);
        r.enterGame();
        long shift = r.boundaryUs - floor;
        for (int i = 0; i < 100; i++) {
            r.play();
            if (i == 50) {
                f.marker(RewindFormat.MARKER_FINAL_KILL);
            }
        }
        long killUs = 0;
        for (TrackRec t : f.trackSent) {
            if (t.tag == RewindFormat.TAG_MARKER && t.body[0] == RewindFormat.MARKER_FINAL_KILL) {
                killUs = t.timeUs;
            }
        }
        r.winAndClose();
        long endConn = f.clock.nowUs;

        assertEquals(1, ids(dir).size());
        FileContents fc = read(r.first);
        for (RecordingMeta m : Arrays.asList(jsonOf(r.first), fc.endMeta)) {
            assertTrue(m.complete);
            assertFalse(m.failed);
            assertTrue("star set while away", m.starred);
            assertTrue("key mark of part 1", m.keyMarked);
            assertEquals(1, m.resumes());
            assertEquals(r.firstId, m.id);
            assertEquals(one.startedAtMs, m.startedAtMs);
            assertEquals("part 1's start", one.gameStartUs, m.gameStartUs);
            assertEquals(r.firstOpen().timeUs, m.gameStartUs);
            assertEquals(endConn - shift, m.endUs);
            assertEquals("played time, away time not counted", m.endUs - m.gameStartUs, m.lengthUs);
            assertTrue(m.lengthUs < endConn - r.firstOpen().timeUs - 30_000_000L);
            assertEquals(2, m.segments);
            assertEquals(RecordingMeta.RESULT_WIN, m.result);
            assertEquals(3, m.markers.size());
            assertEquals(one.markers.get(0).kind, m.markers.get(0).kind);
            assertEquals(one.markers.get(0).tUs, m.markers.get(0).tUs);
            assertEquals(one.markers.get(1).kind, m.markers.get(1).kind);
            assertEquals(one.markers.get(1).tUs, m.markers.get(1).tUs);
            assertEquals("FINAL_KILL", m.markers.get(2).kind);
            assertEquals("the return's marker at its shifted time", killUs - shift, m.markers.get(2).tUs);
        }
        int gameEnds = 0;
        boolean killRecord = false;
        for (TrackRec t : fc.track) {
            if (t.tag == RewindFormat.TAG_GAME_END) {
                gameEnds++;
            }
            killRecord |= t.tag == RewindFormat.TAG_MARKER && t.body[0] == RewindFormat.MARKER_FINAL_KILL
                    && t.timeUs == killUs - shift && t.segment == 2;
        }
        assertEquals("part 1's GAME_END stays, the return's follows", 2, gameEnds);
        assertTrue(killRecord);
    }

    /** A8, round 2 I1: a star attempt during the resume's locked section waits for it and is refused, never lost. */
    @Test
    public void aStarDuringTheResumeWaitsForItsLockAndIsRefused() throws Exception {
        File dir = new File(tmp.getRoot(), "rewind");
        final Runnable[] arm = {null};
        RecordingStore.Locker seam = new RecordingStore.Locker() {
            @Override
            public RecordingStore.Handle open(File cbr, boolean create) throws IOException {
                Runnable a = arm[0];
                if (!create && a != null) {
                    arm[0] = null;
                    a.run();
                }
                return RecordingStore.FILE_LOCKS.open(cbr, create);
            }
        };
        final Fixture f = new Fixture(dir, seam, 1_000_000L);
        final Rejoin r = new Rejoin(f);
        r.playAndLeave(100);
        final com.bedwarsqol.rewind.watch.RecordingLibrary lib = new com.bedwarsqol.rewind.watch.RecordingLibrary(f.store);
        final boolean[] starred = {true};
        final Thread[] star = {null};
        final boolean[] blocked = {false};
        arm[0] = new Runnable() {
            @Override
            public void run() {
                // The writer holds the mutation lock here: a star from the gallery must wait for it.
                star[0] = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        starred[0] = lib.setStarred(r.firstId, true);
                    }
                });
                star[0].start();
                long until = System.nanoTime() + 10_000_000_000L;
                while (star[0].getState() != Thread.State.BLOCKED && System.nanoTime() < until) {
                    Thread.yield();
                }
                blocked[0] = star[0].getState() == Thread.State.BLOCKED;
            }
        };
        r.reconnect(30_000_000L);
        r.enterGame();
        f.step();
        assertNotNull("the resume took the left file's lock", star[0]);
        assertTrue("the star waited for the resume's lock", blocked[0]);
        star[0].join(10_000);
        assertFalse("refused while the game is written, and told so", starred[0]);
        for (int i = 0; i < 20; i++) {
            r.play();
        }
        r.winAndClose();
        assertEquals(1, ids(dir).size());
        assertFalse(jsonOf(r.first).starred);
        assertEquals(1, jsonOf(r.first).resumes());
    }

    // ------------------------------------------------------------------ A6: the earlier file cannot be reopened

    interface Tamper {
        void apply(Rejoin r) throws IOException;
    }

    static byte[] bytesOrNull(File f) throws IOException {
        return f.isFile() ? Files.readAllBytes(f.toPath()) : null;
    }

    /**
     * Part 1, then {@code t} on its files, then the return: the return is a new recording of its own and part 1's
     * files are byte for byte what they were after {@code t}.
     */
    private void assertReturnFallsBack(String what, RecordingStore.Locker locker, Tamper t) throws IOException {
        File dir = new File(tmp.getRoot(), "rewind-" + what);
        Fixture f = new Fixture(dir, locker, 1_000_000L);
        Rejoin r = new Rejoin(f);
        r.playAndLeave(200);
        t.apply(r);
        File json = new File(dir, r.firstId + ".json");
        byte[] cbrBefore = bytesOrNull(r.first);
        byte[] jsonBefore = bytesOrNull(json);
        r.returnAndFinish(60);
        assertArrayEquals(what + ": part 1's .cbr unchanged", cbrBefore, bytesOrNull(r.first));
        assertArrayEquals(what + ": part 1's .json unchanged", jsonBefore, bytesOrNull(json));
        List<String> all = ids(dir);
        all.remove(r.firstId);
        assertEquals(what + ": the return is a recording of its own " + names(dir), 1, all.size());
        File second = new File(dir, all.get(0) + ".cbr");
        FileContents fc = read(second);
        assertTrue(fc.complete);
        assertEquals(Collections.singleton(2), segmentsOf(fc));
        assertNetEquals(f.netSent.subList(r.netReturn, f.netSent.size()), fc.net);
        RecordingMeta m = jsonOf(second);
        assertEquals(0, m.resumes());
        assertEquals("its own start", r.returnOpen().timeUs, m.gameStartUs);
        assertFalse(m.failed);
    }

    @Test
    public void aDeletedEarlierFileGivesANewRecording() throws IOException {
        assertReturnFallsBack("deleted", null, new Tamper() {
            @Override
            public void apply(Rejoin r) {
                for (String n : PruneRules.fileNames(r.firstId)) {
                    assertTrue(new File(r.f.dir, n).delete());
                }
            }
        });
    }

    @Test
    public void anEarlierFileLockedByAnotherHolderGivesANewRecordingAndStaysUntouched() throws IOException {
        final String[] locked = {null};
        RecordingStore.Locker elsewhere = new RecordingStore.Locker() {
            @Override
            public RecordingStore.Handle open(File cbr, boolean create) throws IOException {
                if (!create && locked[0] != null && cbr.getName().equals(locked[0] + ".cbr")) {
                    return null;
                }
                return RecordingStore.FILE_LOCKS.open(cbr, create);
            }
        };
        assertReturnFallsBack("locked", elsewhere, new Tamper() {
            @Override
            public void apply(Rejoin r) {
                locked[0] = r.firstId;
            }
        });
    }

    /** The cut fails (the disk refuses it): part 1 is listed as it was, star included, and the return is not lost. */
    @Test
    public void anEarlierFileThatCannotBeCutGivesANewRecording() throws IOException {
        RecordingStore.Locker uncuttable = new RecordingStore.Locker() {
            @Override
            public RecordingStore.Handle open(File cbr, final boolean create) throws IOException {
                final RecordingStore.Handle real = RecordingStore.FILE_LOCKS.open(cbr, create);
                if (real == null || create) {
                    return real;
                }
                return new RecordingStore.Handle() {
                    @Override
                    public long size() throws IOException {
                        return real.size();
                    }

                    @Override
                    public int read(long position, byte[] dst, int off, int len) throws IOException {
                        return real.read(position, dst, off, len);
                    }

                    @Override
                    public void write(long position, byte[] src, int off, int len) throws IOException {
                        real.write(position, src, off, len);
                    }

                    @Override
                    public void truncate(long size) throws IOException {
                        throw new IOException("truncate refused (test)");
                    }

                    @Override
                    public void force() throws IOException {
                        real.force();
                    }

                    @Override
                    public void close() throws IOException {
                        real.close();
                    }
                };
            }
        };
        assertReturnFallsBack("uncuttable", uncuttable, new Tamper() {
            @Override
            public void apply(Rejoin r) {
                assertTrue(new com.bedwarsqol.rewind.watch.RecordingLibrary(r.f.store).setStarred(r.firstId, true));
            }
        });
    }

    @Test
    public void anEarlierFileInAnotherFormatVersionGivesANewRecording() throws IOException {
        for (final int version : new int[]{1, RewindFormat.FORMAT_VERSION + 1}) {
            assertReturnFallsBack("version" + version, null, new Tamper() {
                @Override
                public void apply(Rejoin r) throws IOException {
                    byte[] b = Files.readAllBytes(r.first.toPath());
                    RewindFormat.putShort(b, 8, version);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(b, 0, 24);
                    RewindFormat.putInt(b, 24, (int) crc.getValue());
                    Files.write(r.first.toPath(), b);
                }
            });
        }
    }

    @Test
    public void anEarlierFileMarkedFailedGivesANewRecording() throws IOException {
        assertReturnFallsBack("failed", null, new Tamper() {
            @Override
            public void apply(Rejoin r) throws IOException {
                RecordingMeta m = jsonOf(r.first);
                m.failed = true;
                Files.write(new File(r.f.dir, r.firstId + ".json").toPath(), m.toUtf8());
            }
        });
    }

    @Test
    public void aFlippedByteInAMiddleNetBlockGivesANewRecording() throws IOException {
        assertReturnFallsBack("flipped", null, new Tamper() {
            @Override
            public void apply(Rejoin r) throws IOException {
                List<RecordingReader.Block> net = new ArrayList<RecordingReader.Block>();
                for (RecordingReader.Block b : read(r.first).blocks) {
                    if (b.type == RewindFormat.BLOCK_NET) {
                        net.add(b);
                    }
                }
                assertTrue("several NET blocks: " + net.size(), net.size() >= 3);
                RecordingReader.Block mid = net.get(net.size() / 2);
                byte[] bytes = Files.readAllBytes(r.first.toPath());
                int at = (int) mid.fileOffset + RewindFormat.BLOCK_HEADER_LENGTH + mid.storedLength / 2;
                bytes[at] ^= 0x10;
                Files.write(r.first.toPath(), bytes);
                assertTrue("the .json still says complete", jsonOf(r.first).complete);
            }
        });
    }

    @Test
    public void anEarlierFileWithoutItsEndGivesANewRecording() throws IOException {
        assertReturnFallsBack("noEnd", null, new Tamper() {
            @Override
            public void apply(Rejoin r) throws IOException {
                List<RecordingReader.Block> blocks = read(r.first).blocks;
                RecordingReader.Block end = blocks.get(blocks.size() - 1);
                assertEquals(RewindFormat.BLOCK_END, end.type);
                byte[] bytes = Files.readAllBytes(r.first.toPath());
                Files.write(r.first.toPath(), Arrays.copyOf(bytes, (int) end.fileOffset));
            }
        });
    }

    @Test
    public void anEarlierFileWithBytesAfterItsEndGivesANewRecording() throws IOException {
        assertReturnFallsBack("afterEnd", null, new Tamper() {
            @Override
            public void apply(Rejoin r) throws IOException {
                byte[] bytes = Files.readAllBytes(r.first.toPath());
                byte[] more = Arrays.copyOf(bytes, bytes.length + 4);
                more[bytes.length] = 0x52;
                Files.write(r.first.toPath(), more);
            }
        });
    }

    @Test
    public void anEarlierFileWhoseIndexDoesNotMatchItsBlocksGivesANewRecording() throws IOException {
        assertReturnFallsBack("index", null, new Tamper() {
            @Override
            public void apply(Rejoin r) throws IOException {
                FileContents fc = read(r.first);
                RecordingReader.Block index = fc.blocks.get(fc.blocks.size() - 2);
                RecordingReader.Block end = fc.blocks.get(fc.blocks.size() - 1);
                assertEquals(RewindFormat.BLOCK_INDEX, index.type);
                List<RecordingReader.IndexEntry> entries = new ArrayList<RecordingReader.IndexEntry>(fc.index);
                RecordingReader.IndexEntry e = entries.get(entries.size() / 2);
                entries.set(entries.size() / 2, new RecordingReader.IndexEntry(e.type, e.segment, e.timeUs + 1,
                        e.fileOffset));
                byte[] bytes = Files.readAllBytes(r.first.toPath());
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                out.write(bytes, 0, (int) index.fileOffset);
                BlockCodec codec = new BlockCodec();
                byte[] payload = BlockCodec.indexPayload(entries);
                int n = codec.encode(RewindFormat.BLOCK_INDEX, 0, index.firstTimeUs, payload, 0, payload.length, true);
                out.write(codec.out(), 0, n);
                n = codec.encode(RewindFormat.BLOCK_END, 0, end.firstTimeUs, end.payload, 0, end.payload.length, false);
                out.write(codec.out(), 0, n);
                codec.close();
                Files.write(r.first.toPath(), out.toByteArray());
                FileContents now = read(r.first);
                assertTrue("still a well-formed complete file", now.complete && !now.tornTail);
            }
        });
    }

    /**
     * Phase 2 reader check: the library's quick check reads a closed recording through its own descriptor (also while
     * a connection is recorded, from the pause menu). A return that opens while that read is under way falls back.
     */
    @Test
    public void aReturnDuringTheLibrarysReadOfTheEarlierFileGivesANewRecording() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        final Rejoin r = new Rejoin(f);
        r.playAndLeave(200);
        final byte[] before = Files.readAllBytes(r.first.toPath());
        final int[] reads = {0};
        com.bedwarsqol.rewind.watch.RecordingLibrary lib = new com.bedwarsqol.rewind.watch.RecordingLibrary(f.store,
                new com.bedwarsqol.rewind.watch.RecordingLibrary.Checker() {
                    @Override
                    public com.bedwarsqol.rewind.watch.LoadedRecording.Problem check(File cbr, File json) {
                        reads[0]++;
                        r.reconnect(30_000_000L);   // the writer reaches the return while this read runs
                        r.enterGame();
                        r.f.step();
                        return null;
                    }
                });
        assertEquals(com.bedwarsqol.rewind.watch.RecordingLibrary.Check.PASSED, lib.check(r.firstId));
        assertEquals(1, reads[0]);
        for (int i = 0; i < 40; i++) {
            r.play();
        }
        r.winAndClose();
        assertArrayEquals(before, Files.readAllBytes(r.first.toPath()));
        assertEquals("the return is a recording of its own", 2, ids(dir).size());
        assertFalse(f.store.isReadHere(r.firstId));
    }

    /** Code review 1, I1: the gallery listing's header read (cbrVersion) is a read too. */
    @Test
    public void aReturnDuringAHeaderReadOfTheEarlierFileGivesANewRecording() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Fixture f = new Fixture(dir, null, 1_000_000L);
        final Rejoin r = new Rejoin(f);
        r.playAndLeave(200);
        final byte[] before = Files.readAllBytes(r.first.toPath());
        final int[] reads = {0};
        f.store.headerReadHook = new Runnable() {
            @Override
            public void run() {
                if (reads[0]++ > 0) {
                    return;
                }
                assertTrue(r.f.store.isReadHere(r.firstId));
                r.reconnect(30_000_000L);   // the writer reaches the return while the header stream is open
                r.enterGame();
                r.f.step();
            }
        };
        assertEquals(RewindFormat.FORMAT_VERSION, f.store.cbrVersion(r.firstId));
        f.store.headerReadHook = null;
        assertTrue(reads[0] >= 1);
        for (int i = 0; i < 40; i++) {
            r.play();
        }
        r.winAndClose();
        assertArrayEquals(before, Files.readAllBytes(r.first.toPath()));
        assertEquals("the return is a recording of its own", 2, ids(dir).size());
        assertFalse(f.store.isReadHere(r.firstId));
    }

    // ------------------------------------------------------------------ helpers used by other tests

    static Set<String> set(String... s) {
        return new HashSet<String>(Arrays.asList(s));
    }
}
