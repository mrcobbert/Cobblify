package com.bedwarsqol.rewind;

import com.bedwarsqol.rewind.RewindWriterTest.FileContents;
import com.bedwarsqol.rewind.RewindWriterTest.Fixture;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;

import static com.bedwarsqol.rewind.RewindWriterTest.ids;
import static com.bedwarsqol.rewind.RewindWriterTest.packet;
import static com.bedwarsqol.rewind.RewindWriterTest.read;
import static com.bedwarsqol.rewind.RewindWriterTest.s01;
import static com.bedwarsqol.rewind.RewindWriterTest.snapshot;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Recovery at start (PLAN "Recovery at start", I3) and pruning over recovered files (A5): crashed
 * games are finalized with INDEX + END and a {@code complete:true, recovered:true} {@code .json}, then
 * pruned like any closed game; a locked file is neither recovered nor pruned, a prefix with no NET
 * record is deleted, and an unknown format version is left alone.
 */
public class RecordingRecoveryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final long START_US = 1_000_000L;
    /** A format version no build knows yet (2 became this build's own with format v2). */
    private static final int FUTURE = RewindFormat.FORMAT_VERSION + 1;

    private enum Json { MISSING, INCOMPLETE }

    /** What a crashed game holds, to compare with the recovered file. */
    private static final class Crashed {
        final String id;
        final long startedAtMs;
        final List<byte[]> net = new ArrayList<byte[]>();
        final byte[] bytes;

        Crashed(String id, long startedAtMs, byte[] bytes) {
            this.id = id;
            this.startedAtMs = startedAtMs;
            this.bytes = bytes;
        }
    }

    private static byte[] fileHeader(long baseEpochMs, int version) {
        byte[] h = BlockCodec.fileHeader(baseEpochMs);
        if (version != RewindFormat.FORMAT_VERSION) {
            RewindFormat.putShort(h, 8, version);
            CRC32 c = new CRC32();
            c.update(h, 0, 24);
            RewindFormat.putInt(h, 24, (int) c.getValue());
        }
        return h;
    }

    private static void block(ByteArrayOutputStream out, BlockCodec codec, int type, int segment, long t, byte[] raw) {
        int n = codec.encode(type, segment, t, raw, 0, raw.length, true);
        out.write(codec.out(), 0, n);
    }

    /**
     * A crashed game: valid blocks (HEADER, NET when {@code withNet}, TRACK with GAME_START and ticks,
     * an optional KEY marker), then a torn half block; {@code .json} missing or {@code complete:false}.
     */
    private static Crashed writeCrashed(File dir, String id, long baseEpochMs, boolean key, Json json,
                                        boolean withNet) throws IOException {
        return writeCrashed(dir, id, baseEpochMs, key, json, withNet, RewindFormat.FORMAT_VERSION, null);
    }

    /** As above, with the header's {@code version} and {@code ext} extension records (tag, record bytes) in TRACK. */
    private static Crashed writeCrashed(File dir, String id, long baseEpochMs, boolean key, Json json,
                                        boolean withNet, int version, List<byte[]> ext) throws IOException {
        dir.mkdirs();
        BlockCodec codec = new BlockCodec();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] h = fileHeader(baseEpochMs, version);
        out.write(h, 0, h.length);
        long startedAtMs = baseEpochMs + START_US / 1000;
        Crashed c;
        block(out, codec, RewindFormat.BLOCK_HEADER, 0, START_US,
                BlockCodec.headerPayload(RewindFormat.SOURCE_CLIENT_SNAPSHOT, snapshot(0)));
        List<byte[]> net = new ArrayList<byte[]>();
        if (withNet) {
            net.add(s01(5, 0));
            for (int i = 0; i < 8; i++) {
                net.add(packet(0x14 + i, 12 + i, i));
            }
            byte[] payload = new byte[4096];
            int p = 0;
            for (byte[] pk : net) {
                p = RewindFormat.putVarInt(payload, p, 1_000);
                p = RewindFormat.putVarInt(payload, p, pk.length);
                System.arraycopy(pk, 0, payload, p, pk.length);
                p += pk.length;
            }
            block(out, codec, RewindFormat.BLOCK_NET, 0, START_US - 1_000, Arrays.copyOf(payload, p));
        }
        SelfTrackEncoder enc = new SelfTrackEncoder();
        byte[] track = new byte[4096];
        int p = RewindFormat.putVarInt(track, 0, 0);
        track[p++] = RewindFormat.TAG_GAME_START;
        track[p++] = 0; // backUs: the game started at this record
        for (int i = 0; i < 3; i++) {
            int n = enc.tick(i, 70, 0, 1f, 2f, 3f, 0, 0, -1, 0);
            p = RewindFormat.putVarInt(track, p, 50_000);
            track[p++] = RewindFormat.TAG_TICK;
            System.arraycopy(enc.buffer(), 0, track, p, n);
            p += n;
        }
        if (ext != null) {
            for (byte[] e : ext) { // {tag, varint len, body...}, all at the last tick's time
                p = RewindFormat.putVarInt(track, p, 0);
                System.arraycopy(e, 0, track, p, e.length);
                p += e.length;
            }
        }
        if (key) {
            p = RewindFormat.putVarInt(track, p, 10);
            track[p++] = RewindFormat.TAG_MARKER;
            track[p++] = RewindFormat.MARKER_KEY;
        }
        block(out, codec, RewindFormat.BLOCK_TRACK, 0, START_US, Arrays.copyOf(track, p));
        // The torn tail: half of a further NET block.
        byte[] more = new byte[]{(byte) 0x90, 0x4E, 3, 0x30, 1, 2};
        int n = codec.encode(RewindFormat.BLOCK_NET, 0, START_US + 200_000, more, 0, more.length, false);
        out.write(codec.out(), 0, n / 2);
        codec.close();
        byte[] bytes = out.toByteArray();
        Files.write(new File(dir, id + ".cbr").toPath(), bytes);
        if (json == Json.INCOMPLETE) {
            RecordingMeta m = new RecordingMeta();
            m.id = id;
            m.complete = false;
            m.startedAtMs = startedAtMs;
            m.gameStartUs = START_US;
            m.mode = "BEDWARS_EIGHT_TWO";
            m.server = RecordingMeta.SERVER_HYPIXEL;
            Files.write(new File(dir, id + ".json").toPath(), m.toUtf8());
        }
        c = new Crashed(id, startedAtMs, bytes);
        c.net.addAll(net);
        return c;
    }

    private static String crashedId(int i) {
        return String.format("202009%02d-120000-%04x", i + 1, 0xc000 + i);
    }

    private static long crashedBase(int i) {
        return 1_600_000_000_000L + i * 86_400_000L;
    }

    /** FILE_LOCKS, except that {@code lockedId}'s file is held by "another instance". */
    private static RecordingStore.Locker lockedElsewhere(final String lockedId) {
        return new RecordingStore.Locker() {
            @Override
            public RecordingStore.Handle open(File cbr, boolean create) throws IOException {
                if (cbr.getName().equals(lockedId + ".cbr")) {
                    return null;
                }
                return RecordingStore.FILE_LOCKS.open(cbr, create);
            }
        };
    }

    private static void assertRecovered(File dir, Crashed c, boolean key) throws IOException {
        File cbr = new File(dir, c.id + ".cbr");
        FileContents fc = read(cbr);
        assertTrue(c.id + " complete", fc.complete);
        assertFalse(c.id + " torn tail removed", fc.tornTail);
        int b = fc.blocks.size();
        assertEquals(RewindFormat.BLOCK_INDEX, fc.blocks.get(b - 2).type);
        assertEquals(RewindFormat.BLOCK_END, fc.blocks.get(b - 1).type);
        assertEquals("index covers the data blocks", b - 2, fc.index.size());
        assertEquals(c.net.size(), fc.net.size());
        for (int i = 0; i < c.net.size(); i++) {
            assertArrayEquals(c.net.get(i), fc.net.get(i).bytes);
        }
        RecordingMeta json = RewindWriterTest.jsonOf(cbr);
        for (RecordingMeta m : Arrays.asList(json, fc.endMeta)) {
            assertTrue(m.complete);
            assertTrue(m.recovered);
            assertEquals("recovered", m.endedBy);
            assertEquals(c.id, m.id);
            assertEquals(c.startedAtMs, m.startedAtMs);
            assertEquals(START_US, m.gameStartUs);
            assertEquals(key, m.keyMarked);
            assertEquals(key ? 1 : 0, m.markers.size());
            assertEquals(START_US + 150_000L + (key ? 10 : 0), m.endUs);
            assertEquals(m.endUs - m.gameStartUs, m.lengthUs);
        }
        assertTrue(new File(dir, c.id + ".stats.json").isFile());
        RewindCheck.Summary s = RewindCheck.summarize(cbr);
        assertTrue(s.complete);
        assertFalse(s.tornTail);
    }

    @Test
    public void elevenCrashedGamesAreRecoveredThenTenCleanGamesPruneThemToTheKeyMarkedOne() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        List<Crashed> crashed = new ArrayList<Crashed>();
        int keyIndex = 3;
        for (int i = 0; i < 11; i++) {
            crashed.add(writeCrashed(dir, crashedId(i), crashedBase(i), i == keyIndex,
                    i % 2 == 0 ? Json.MISSING : Json.INCOMPLETE, true));
        }
        // Held by another running instance: the oldest, so pruning would otherwise take it first.
        String lockedId = "20200101-120000-1111";
        Crashed locked = writeCrashed(dir, lockedId, 1_577_000_000_000L, false, Json.INCOMPLETE, true);
        byte[] lockedJson = Files.readAllBytes(new File(dir, lockedId + ".json").toPath());
        // No NET record: nothing to replay, deleted.
        String noNetId = "20200102-120000-2222";
        writeCrashed(dir, noNetId, 1_577_100_000_000L, false, Json.INCOMPLETE, false);
        // A future format version: left alone.
        String futureId = "20200103-120000-3333";
        byte[] future = new byte[64];
        System.arraycopy(fileHeader(1_577_200_000_000L, FUTURE), 0, future, 0, RewindFormat.FILE_HEADER_LENGTH);
        Files.write(new File(dir, futureId + ".cbr").toPath(), future);

        Fixture f = new Fixture(dir, lockedElsewhere(lockedId), 1_000_000L);
        f.writer.recoverAndPrune();

        assertEquals(11, f.writer.recovered());
        assertEquals(1, f.writer.recoveryDeleted());
        for (int i = 0; i < 11; i++) {
            assertRecovered(dir, crashed.get(i), i == keyIndex);
        }
        assertEquals("10 unmarked recovered games are exactly the keep count", 0, f.writer.pruned());
        assertArrayEquals("locked file untouched", locked.bytes,
                Files.readAllBytes(new File(dir, lockedId + ".cbr").toPath()));
        assertArrayEquals(lockedJson, Files.readAllBytes(new File(dir, lockedId + ".json").toPath()));
        assertFalse(new File(dir, lockedId + ".stats.json").exists());
        for (String name : PruneRules.fileNames(noNetId)) {
            assertFalse("no-NET prefix deleted: " + name, new File(dir, name).exists());
        }
        assertArrayEquals("future version untouched", future,
                Files.readAllBytes(new File(dir, futureId + ".cbr").toPath()));
        assertFalse(new File(dir, futureId + ".json").exists());

        // Ten clean games, newer than every crashed one.
        Set<String> before = new HashSet<String>(ids(dir));
        for (int g = 0; g < 10; g++) {
            f.connect(true, 512, 16);
            f.advance(1_000);
            f.netBoundary(0, null, s01(9, 0));
            f.clientBoundary(0, snapshot(0));
            f.tick(g);
            f.step();
            f.advance(3_000_000L);
            f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
            f.step();
        }
        Set<String> clean = new TreeSet<String>(ids(dir));
        clean.removeAll(before);
        assertEquals("ten clean games written", 10, clean.size());
        for (String id : clean) {
            RecordingMeta m = RewindWriterTest.jsonOf(new File(dir, id + ".cbr"));
            assertTrue(m.complete);
            assertFalse(m.recovered);
        }
        Set<String> expected = new TreeSet<String>(clean);
        expected.add(crashed.get(keyIndex).id);
        expected.add(lockedId);
        expected.add(futureId);
        assertEquals(expected, new TreeSet<String>(ids(dir)));
        assertEquals(10, f.writer.pruned());
        assertArrayEquals("locked file still untouched", locked.bytes,
                Files.readAllBytes(new File(dir, lockedId + ".cbr").toPath()));
    }

    // ------------------------------------------------------------------ code review 2, I5: unsupported formats

    /** A closed recording whose {@code .cbr} header says {@code cbrVersion} (-1: an unreadable header). */
    private static byte[] writeClosedVersion(File dir, String id, long startedAtMs, int cbrVersion, int jsonFormat)
            throws IOException {
        RewindWriterTest.writeClosed(dir, id, startedAtMs, false, false);
        File cbr = new File(dir, id + ".cbr");
        byte[] bytes = Files.readAllBytes(cbr.toPath());
        if (cbrVersion < 0) {
            for (int i = 0; i < RewindFormat.FILE_HEADER_LENGTH; i++) {
                bytes[i] = (byte) (0x5A ^ i);                                // not our magic, no valid CRC
            }
        } else {
            System.arraycopy(fileHeader(startedAtMs, cbrVersion), 0, bytes, 0, RewindFormat.FILE_HEADER_LENGTH);
        }
        Files.write(cbr.toPath(), bytes);
        if (jsonFormat != RewindFormat.FORMAT_VERSION) {
            RecordingMeta m = RecordingMeta.fromUtf8(Files.readAllBytes(new File(dir, id + ".json").toPath()));
            m.format = jsonFormat;
            Files.write(new File(dir, id + ".json").toPath(), m.toUtf8());
        }
        return bytes;
    }

    private static String closedId(int i) {
        return String.format("202105%02d-120000-%04x", i + 1, 0xd000 + i);
    }

    private static long closedStart(int i) {
        return 1_620_000_000_000L + i * 86_400_000L;
    }

    /** The reviewer's sequence: eleven complete future-version recordings, none may be pruned. */
    @Test
    public void elevenCompleteFutureVersionRecordingsAreNeverPrunedOrRecovered() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        List<byte[]> bytes = new ArrayList<byte[]>();
        for (int i = 0; i < 11; i++) {
            bytes.add(writeClosedVersion(dir, closedId(i), closedStart(i), FUTURE, FUTURE));
        }
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(0, f.writer.pruned());
        assertEquals(0, f.writer.recovered());
        assertEquals(11, ids(dir).size());
        for (int i = 0; i < 11; i++) {
            assertArrayEquals(bytes.get(i), Files.readAllBytes(new File(dir, closedId(i) + ".cbr").toPath()));
        }
    }

    /** An older future-version recording among ten newer ones: not counted, so nothing is deleted; later closes keep it. */
    @Test
    public void anOlderUnsupportedRecordingIsNotCountedAndNeverDeleted() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        byte[] v2 = writeClosedVersion(dir, closedId(0), closedStart(0), FUTURE, FUTURE);
        for (int i = 1; i <= 10; i++) {
            writeClosedVersion(dir, closedId(i), closedStart(i), RewindFormat.FORMAT_VERSION, RewindFormat.FORMAT_VERSION);
        }
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(0, f.writer.pruned());
        assertEquals(11, ids(dir).size());
        // One more game closes: the oldest supported one goes, the future-version one stays.
        f.connect(true, 512, 16);
        f.advance(1_000);
        f.netBoundary(0, null, s01(9, 0));
        f.clientBoundary(0, snapshot(0));
        f.tick(1);
        f.step();
        f.advance(3_000_000L);
        f.submit(f.rules.onDisconnect(f.clock.nowUs, false));
        f.step();
        assertEquals(1, f.writer.pruned());
        List<String> left = ids(dir);
        assertEquals(11 + 1 - 1, left.size());
        assertTrue("the future-version recording stays", left.contains(closedId(0)));
        assertFalse("the oldest supported recording went", left.contains(closedId(1)));
        assertArrayEquals(v2, Files.readAllBytes(new File(dir, closedId(0) + ".cbr").toPath()));
    }

    /** A supported {@code .cbr} with a future-version {@code .json}: the header decides, it is an ordinary recording. */
    @Test
    public void aFutureJsonNextToASupportedCbrIsAnOrdinaryRecording() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        writeClosedVersion(dir, closedId(0), closedStart(0), RewindFormat.FORMAT_VERSION, FUTURE);
        for (int i = 1; i <= 10; i++) {
            writeClosedVersion(dir, closedId(i), closedStart(i), RewindFormat.FORMAT_VERSION, RewindFormat.FORMAT_VERSION);
        }
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(1, f.writer.pruned());
        assertFalse(ids(dir).contains(closedId(0)));
    }

    /** A future-version {@code .cbr} with a supported {@code .json} that says complete: the header decides, left alone. */
    @Test
    public void aSupportedJsonNextToAFutureCbrIsLeftAlone() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        byte[] v2 = writeClosedVersion(dir, closedId(0), closedStart(0), FUTURE, RewindFormat.FORMAT_VERSION);
        for (int i = 1; i <= 10; i++) {
            writeClosedVersion(dir, closedId(i), closedStart(i), RewindFormat.FORMAT_VERSION, RewindFormat.FORMAT_VERSION);
        }
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(0, f.writer.pruned());
        assertEquals(11, ids(dir).size());
        assertArrayEquals(v2, Files.readAllBytes(new File(dir, closedId(0) + ".cbr").toPath()));
    }

    /** An unreadable header is left alone, whatever its {@code .json} says, and never deleted by recovery. */
    @Test
    public void anUnreadableHeaderIsLeftAloneNotPrunedOrDeleted() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        byte[] garbage = writeClosedVersion(dir, closedId(0), closedStart(0), -1, RewindFormat.FORMAT_VERSION);
        for (int i = 1; i <= 10; i++) {
            writeClosedVersion(dir, closedId(i), closedStart(i), RewindFormat.FORMAT_VERSION, RewindFormat.FORMAT_VERSION);
        }
        // No .json at all: a crashed file whose header cannot be read, and an empty one.
        String noJson = "20200104-120000-4444";
        byte[] noJsonBytes = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22,
                23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33};
        Files.write(new File(dir, noJson + ".cbr").toPath(), noJsonBytes);
        String empty = "20200105-120000-5555";
        Files.write(new File(dir, empty + ".cbr").toPath(), new byte[0]);
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(0, f.writer.pruned());
        assertEquals(0, f.writer.recoveryDeleted());
        assertEquals(0, f.writer.recovered());
        assertEquals(13, ids(dir).size());
        assertArrayEquals(garbage, Files.readAllBytes(new File(dir, closedId(0) + ".cbr").toPath()));
        assertArrayEquals(noJsonBytes, Files.readAllBytes(new File(dir, noJson + ".cbr").toPath()));
        assertTrue(new File(dir, empty + ".cbr").isFile());
    }

    // ------------------------------------------------------------------ format v2 (A2)

    private static int statsFormat(File dir, String id) throws IOException {
        String json = new String(Files.readAllBytes(new File(dir, id + ".stats.json").toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        return new com.google.gson.JsonParser().parse(json).getAsJsonObject().get("format").getAsInt();
    }

    /** A crashed v1 game is finalized as v1: its header is untouched and its metadata and stats say format 1. */
    @Test
    public void aCrashedV1PrefixIsFinalizedInItsOwnVersion() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Crashed c = writeCrashed(dir, crashedId(0), crashedBase(0), true, Json.MISSING, true, 1, null);
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(1, f.writer.recovered());
        File cbr = new File(dir, c.id + ".cbr");
        byte[] after = Files.readAllBytes(cbr.toPath());
        assertArrayEquals("no v2 header written over a v1 prefix",
                Arrays.copyOf(c.bytes, RewindFormat.FILE_HEADER_LENGTH),
                Arrays.copyOf(after, RewindFormat.FILE_HEADER_LENGTH));
        assertEquals(1, RewindFormat.getU16(after, 8));
        assertRecovered(dir, c, true);
        assertEquals(1, RewindWriterTest.jsonOf(cbr).format);
        assertEquals(1, read(cbr).endMeta.format);
        assertEquals(1, statsFormat(dir, c.id));
    }

    /** A crashed v2 game keeps its extension records through recovery, and its metadata says format 2. */
    @Test
    public void aCrashedV2PrefixKeepsItsExtensionRecords() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        ExtCodec codec = new ExtCodec();
        List<byte[]> ext = new ArrayList<byte[]>();
        List<byte[]> bodies = new ArrayList<byte[]>();
        int[] tags = {RewindFormat.TAG_TICK_HEAD, RewindFormat.TAG_SOUND, RewindFormat.TAG_USE, 0x7E};
        for (int i = 0; i < tags.length; i++) {
            int n;
            if (i == 0) {
                n = codec.tickHead(3);
            } else if (i == 1) {
                n = codec.sound("step.grass", 1f, 70f, 2f, 0.15f, 1f);
            } else if (i == 2) {
                n = codec.use(72_000);
            } else {
                n = codec.fov(70f); // a tag this build has no name for, same framing
            }
            byte[] rec = new byte[1 + n];
            rec[0] = (byte) tags[i];
            System.arraycopy(codec.buffer(), 0, rec, 1, n);
            ext.add(rec);
            bodies.add(ExtCodecTest.body(codec, n));
        }
        Crashed c = writeCrashed(dir, crashedId(1), crashedBase(1), false, Json.INCOMPLETE, true,
                RewindFormat.FORMAT_VERSION, ext);
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(1, f.writer.recovered());
        File cbr = new File(dir, c.id + ".cbr");
        assertRecovered(dir, c, false);
        assertEquals(2, RewindFormat.getU16(Files.readAllBytes(cbr.toPath()), 8));
        FileContents fc = read(cbr);
        List<RewindWriterTest.TrackRec> found = new ArrayList<RewindWriterTest.TrackRec>();
        for (RewindWriterTest.TrackRec t : fc.track) {
            if (RewindFormat.isExtensionTag(t.tag)) {
                found.add(t);
            }
        }
        assertEquals(tags.length, found.size());
        for (int i = 0; i < tags.length; i++) {
            assertEquals(tags[i], found.get(i).tag);
            assertArrayEquals(bodies.get(i), found.get(i).body);
        }
        assertEquals(2, RewindWriterTest.jsonOf(cbr).format);
        assertEquals(2, fc.endMeta.format);
        assertEquals(2, statsFormat(dir, c.id));
    }

    // ------------------------------------------------------------------ a crash while a return is recorded (A7, I1)

    /** FILE_LOCKS that keeps every handle, so a test can "crash" (release every lock, finalize nothing). */
    private static final class Crashable implements RecordingStore.Locker {
        final List<RecordingStore.Handle> handles = new ArrayList<RecordingStore.Handle>();
        String refuse;

        @Override
        public RecordingStore.Handle open(File cbr, boolean create) throws IOException {
            if (!create && refuse != null && cbr.getName().equals(refuse + ".cbr")) {
                return null;
            }
            RecordingStore.Handle h = RecordingStore.FILE_LOCKS.open(cbr, create);
            if (h != null) {
                handles.add(h);
            }
            return h;
        }

        void crash() throws IOException {
            for (RecordingStore.Handle h : handles) {
                h.close();
            }
        }
    }

    /**
     * Part 1, the return, {@code ticks} ticks of returning play with the live tails synced, then the process dies
     * without a close. Returns the recorder.
     */
    private static RewindWriterTest.Rejoin crashDuringTheReturn(File dir, Crashable locker, boolean refuseResume)
            throws IOException {
        Fixture f = new Fixture(dir, locker, 1_000_000L);
        RewindWriterTest.Rejoin r = new RewindWriterTest.Rejoin(f);
        r.playAndLeave(200);
        if (refuseResume) {
            locker.refuse = r.firstId;
        }
        r.reconnect(30_000_000L);
        r.enterGame();
        for (int i = 0; i < 80; i++) {
            r.play();
        }
        f.advance(RewindWriter.SYNC_INTERVAL_US);
        f.step();                                           // the live tails reach the file
        for (int i = 0; i < 3; i++) {
            r.play();                                       // committed, never synced: lost with the process
        }
        locker.crash();
        return r;
    }

    /** A7: recovery leaves one valid, complete recording holding part 1 and the return up to its last synced block. */
    @Test
    public void aCrashDuringTheReturnIsRecoveredAsOneRecordingOfBothParts() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Crashable locker = new Crashable();
        RewindWriterTest.Rejoin r = crashDuringTheReturn(dir, locker, false);
        assertEquals("one file while the return is written", 1, ids(dir).size());
        assertFalse(RewindWriterTest.jsonOf(r.first).complete);
        assertEquals("part 1's END was cut for the return", null, read(r.first).endMeta);

        Fixture g = new Fixture(dir, null, 900_000_000L);
        g.writer.recoverAndPrune();
        assertEquals(1, g.writer.recovered());
        assertEquals(java.util.Collections.singletonList(r.firstId), ids(dir));
        FileContents fc = read(r.first);
        assertTrue(fc.complete);
        assertFalse(fc.tornTail);
        assertEquals(1, fc.indexBlocks);
        assertEquals(1, fc.endBlocks);
        assertEquals(new TreeSet<Integer>(Arrays.asList(1, 2)), RewindWriterTest.segmentsOf(fc));
        RewindWriterTest.assertTimesAndSegmentsOnlyIncrease(fc);
        List<RewindWriterTest.NetRec> one = RewindWriterTest.netOfSegment(fc.net, 1);
        RewindWriterTest.assertNetEquals(r.f.netSent.subList(0, r.netPartOne), one);
        List<RewindWriterTest.NetRec> two = RewindWriterTest.netOfSegment(fc.net, 2);
        int sent = r.f.netSent.size() - r.netReturn;
        assertTrue("the return up to its last synced block: " + two.size() + " of " + sent,
                two.size() > 0 && two.size() < sent);
        for (int i = 0; i < two.size(); i++) {
            assertArrayEquals(r.f.netSent.get(r.netReturn + i).bytes, two.get(i).bytes);
        }
        assertTrue(two.get(0).timeUs >= one.get(one.size() - 1).timeUs);
        for (RecordingMeta m : Arrays.asList(RewindWriterTest.jsonOf(r.first), fc.endMeta)) {
            assertTrue(m.complete);
            assertTrue(m.recovered);
            assertEquals(r.firstId, m.id);
            assertEquals("part 1's start", r.firstOpen().timeUs, m.gameStartUs);
            assertEquals(1, m.resumes());
            assertTrue(m.keyMarked);
            assertEquals(m.endUs - m.gameStartUs, m.lengthUs);
            assertEquals(2, m.segments);
        }
        RewindCheck.Summary s = RewindCheck.summarize(r.first);
        assertEquals(s.line(), 0, s.exitCode());
    }

    /** Killed between the return's first write (the .json) and its cut: part 1 comes back whole, with its star. */
    @Test
    public void aCrashBeforeTheReturnsCutKeepsTheStar() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        RewindWriterTest.Rejoin r = new RewindWriterTest.Rejoin(new Fixture(dir, null, 1_000_000L));
        r.playAndLeave(200);
        byte[] cbr = Files.readAllBytes(r.first.toPath());
        RecordingMeta m = RewindWriterTest.jsonOf(r.first);
        m.starred = true; // set in the gallery after the close: the END does not have it
        m.complete = false;
        Files.write(new File(dir, r.firstId + ".json").toPath(), m.toUtf8());

        Fixture g = new Fixture(dir, null, 900_000_000L);
        g.writer.recoverAndPrune();
        assertEquals(1, g.writer.recovered());
        assertArrayEquals(cbr, Files.readAllBytes(r.first.toPath()));
        RecordingMeta after = RewindWriterTest.jsonOf(r.first);
        assertTrue(after.complete);
        assertTrue(after.starred);
    }

    /** I1: the merged file recovered with its {@code .json} lost keeps part 1's logical start (earliest GAME_START). */
    @Test
    public void aMergedFileRecoveredWithoutItsJsonKeepsTheFirstPartsStart() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Crashable locker = new Crashable();
        RewindWriterTest.Rejoin r = crashDuringTheReturn(dir, locker, false);
        assertTrue(new File(dir, r.firstId + ".json").delete());
        Fixture g = new Fixture(dir, null, 900_000_000L);
        g.writer.recoverAndPrune();
        assertEquals(1, g.writer.recovered());
        RecordingMeta m = RewindWriterTest.jsonOf(r.first);
        assertEquals("earliest GAME_START: part 1's", r.firstOpen().timeUs, m.gameStartUs);
    }

    /** I1: a fallback file (the return as a recording of its own) recovered without its {@code .json} keeps its start. */
    @Test
    public void aFallbackFileRecoveredWithoutItsJsonKeepsItsOwnStart() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        Crashable locker = new Crashable();
        RewindWriterTest.Rejoin r = crashDuringTheReturn(dir, locker, true);
        List<String> all = ids(dir);
        all.remove(r.firstId);
        assertEquals(1, all.size());
        String second = all.get(0);
        assertTrue(new File(dir, second + ".json").delete());
        Fixture g = new Fixture(dir, null, 900_000_000L);
        g.writer.recoverAndPrune();
        assertEquals(1, g.writer.recovered());
        RecordingMeta m = RewindWriterTest.jsonOf(new File(dir, second + ".cbr"));
        assertEquals("its own GAME_START", r.returnOpen().timeUs, m.gameStartUs);
        assertEquals("part 1 is its own recording, as it was", r.firstOpen().timeUs,
                RewindWriterTest.jsonOf(r.first).gameStartUs);
    }

    @Test
    public void startUpPrunesRecoveredGamesBeyondTheKeepCount() throws IOException {
        File dir = new File(tmp.getRoot(), "rewind");
        for (int i = 0; i < 12; i++) {
            writeCrashed(dir, crashedId(i), crashedBase(i), false, Json.INCOMPLETE, true);
        }
        Fixture f = new Fixture(dir, null, 1_000_000L);
        f.writer.recoverAndPrune();
        assertEquals(12, f.writer.recovered());
        assertEquals(2, f.writer.pruned());
        List<String> left = ids(dir);
        assertEquals(10, left.size());
        assertFalse("oldest pruned", left.contains(crashedId(0)));
        assertFalse(left.contains(crashedId(1)));
        assertTrue(left.contains(crashedId(11)));
    }
}
