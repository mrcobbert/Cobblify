package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.RewindFormat;
import com.bedwarsqol.rewind.RewindFormat.Cursor;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The packets that put a world back ({@link WorldHistory}): which mark a jump uses, what is handed over there and how
 * old it is, and that a record nobody can undo makes the jump a full rebuild. Whether vanilla's world then equals a
 * replayed one is {@code InPlaceSeekTest}'s job.
 */
public class WorldHistoryTest {

    private static final long ORIGIN = 9_000_000L;
    private static final long TICK = Timeline.TICK_US;
    private static final int END = 400;
    private static final int MOB = 7;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final TreeMap<Integer, List<byte[]>> packets = new TreeMap<Integer, List<byte[]>>();
    private LoadedRecording recording;

    @After
    public void close() {
        if (recording != null) {
            recording.close();
        }
    }

    private void at(int tick, byte[]... all) {
        packets.computeIfAbsent(tick, t -> new ArrayList<byte[]>()).addAll(Arrays.asList(all));
    }

    /** The recording of what {@link #at} was given (S01 at the origin, one chunk), and its history. */
    private WorldHistory history() throws IOException {
        TickFeederTest.Rec rec = new TickFeederTest.Rec()
                .segment(1, new byte[][]{RecordingFixture.joinGame(0)}, null)
                .at(ORIGIN, RecordingFixture.joinGame(0));
        at(1, Pk.chunk(0, 0, 1, 16, true));
        for (int t = 0; t <= END; t++) {
            for (byte[] p : packets.getOrDefault(t, Collections.<byte[]>emptyList())) {
                rec.at(ORIGIN + t * TICK, p);
            }
        }
        rec.at(ORIGIN + END * TICK, Pk.chat("end"));
        recording = rec.load(tmp.newFolder(), ORIGIN + TICK, ORIGIN + END * TICK);
        return WorldHistory.build(recording, state -> state < 256 << 4);
    }

    private static List<byte[]> standing(WorldHistory h, long tick, long now, int id) {
        List<byte[]> out = new ArrayList<byte[]>();
        h.standing(tick, now, (kind, fedAt, timeUs, position, buf) -> {
            if (kind != WorldHistory.Kind.LOCAL && RewindFormat.packetId(buf, 0, buf.length) == id) {
                out.add(buf);
            }
        });
        return out;
    }

    private static byte[] last(WorldHistory h, long tick, long now, int id) {
        List<byte[]> all = standing(h, tick, now, id);
        assertTrue("a packet " + id, !all.isEmpty());
        return all.get(all.size() - 1);
    }

    private static Cursor body(byte[] packet) {
        return new Cursor(packet, 1, packet.length);
    }

    private static int[] duration(byte[] effect) {
        Cursor c = body(effect);
        c.varInt();
        c.u8();
        return new int[]{c.i8(), c.varInt()};
    }

    /** Ticks run once the record of recorded tick {@code t} is in the world: it is fed before the tick at its time. */
    private long after(int t) {
        long k = 0;
        while (recording.timeline().timeOfTick(k) < ORIGIN + t * TICK) {
            k++;
        }
        return k + 1;
    }

    // ---------------- which mark ----------------

    @Test
    public void aJumpGoesBackToAMarkSecondsBeforeItsTarget() throws IOException {
        WorldHistory h = history();
        assertEquals("100 real ticks at least", 200, h.markFor(300, 350));
        assertEquals(200, h.markFor(339, 340));
        assertEquals(240, h.markFor(340, 341));
        assertEquals("the mark right after the world began", 1, h.markFor(101, 300));
        assertEquals("too close to it: what is short-lived would be missing", -1, h.markFor(100, 300));
    }

    /** Code review 2, I1: its only thrust is in its spawn packet, so no mark is set down in the middle of a flight. */
    @Test
    public void noMarkIsUsedWhileAFireballFlies() throws IOException {
        at(170, Pk.fireball(7, 0, 128, 0, 800, 0, 0));
        at(230, Pk.destroy(7));
        WorldHistory h = history();
        assertEquals("the last mark before it was thrown", 160, h.markFor(320, 350));
        assertEquals("it is over", 240, h.markFor(340, 350));
        assertEquals("before it", 160, h.markFor(261, 350));

        packets.clear();
        at(20, Pk.fireball(7, 0, 128, 0, 800, 0, 0)); // and nobody ever takes it away
        at(30, Pk.fireball(8, 0, 128, 0, 800, 0, 0));
        recording.close();
        h = history();
        assertEquals(1, h.markFor(330, 390));
        assertEquals("too many ticks to run again", -1, h.markFor(385, 390));
    }

    @Test
    public void anotherRecordedWorldIsARebuild() throws IOException {
        at(200, RecordingFixture.respawn(-1));
        WorldHistory h = history();
        long begun = after(200);
        assertEquals(-1, h.markFor(150, 300));
        assertTrue(h.markFor(150, 190) > 0);
        assertEquals("the new world's first mark", begun, h.markFor(begun + 100, 390));
        assertEquals(-1, h.markFor(begun + 99, 390));
    }

    /** Review round 1, B2: what the client works out by itself, or nobody here knows, is never handed over. */
    @Test
    public void aRecordThatCannotBeUndoneMakesEveryLaterJumpARebuild() throws IOException {
        Map<String, byte[]> cases = new TreeMap<String, byte[]>();
        cases.put("a piston", new Pk(0x24).pos(3, 5, 3).b(0, 2).var(33).done());
        cases.put("a sticky piston", new Pk(0x24).pos(3, 5, 3).b(1, 2).var(29).done());
        cases.put("a falling block", new Pk(0x0E).var(50).b(70).i(0).i(0).i(0).b(0, 0).i(0).done());
        cases.put("a bed that is not there", new Pk(0x0A).var(MOB).pos(1, 4, 1).done());
        cases.put("a moving border", new Pk(0x44).var(1).d(100).d(50).var(5000).done());
        cases.put("a border that begins moving", new Pk(0x44).var(3).d(0).d(0).d(100).d(50).var(5000).var(29999984)
                .var(15).var(5).done());
        cases.put("an unknown block", Pk.block(1, 4, 1, 300 << 4));
        cases.put("a chunk of a wrong size", new Pk(0x21).i(4).i(4).b(1).s(1).var(9).raw(new byte[9]).done());
        cases.put("a cut packet", new byte[]{0x1C, MOB, 0x66, 1});
        cases.put("an unknown title action", new Pk(0x45).var(9).done());
        cases.put("an unknown game state", new Pk(0x2B).b(77).f(0).done());
        for (Map.Entry<String, byte[]> c : cases.entrySet()) {
            packets.clear();
            at(5, Pk.mob(MOB, 54, 8, 4, 8));
            at(170, c.getValue());
            WorldHistory h = history();
            long fed = after(170);
            assertEquals(c.getKey(), 1, h.unusableWorlds());
            assertEquals(c.getKey() + ": a mark after it", -1, h.markFor(380, 390));
            assertEquals(c.getKey() + ": a mark before it", -1, h.markFor(150, fed));
            assertTrue(c.getKey() + ": before it happened", h.markFor(150, fed - 1) > 0);
            recording.close();
        }
    }

    /** Vanilla never slows another player down, but riding stops them; where they get off the server has to say. */
    @Test
    public void aPlayersLastSpeedStaysUntilTheyRide() throws IOException {
        int player = 31;
        byte[] push = new Pk(0x12).var(player).s(0).s(800).s(0).done();
        UUID id = new UUID(1, 2);
        at(5, new Pk(0x38).var(0).var(1).uuid(id).str("Fake").var(0).var(0).var(50).b(0).done());
        at(5, new Pk(0x0C).var(player).uuid(id).i(0).i(Pk.at(4)).i(0).b(0, 0).s(0).b(0x66).f(20f)
                .b(0x7F).done());
        at(5, Pk.mob(MOB, 54, 8, 4, 8));
        at(10, push);
        WorldHistory h = history();
        assertArrayEquals(push, last(h, 200, 350, 0x12));
        recording.close();

        at(20, new Pk(0x1B).i(player).i(MOB).b(0).done());
        at(25, push);
        at(30, new Pk(0x1B).i(player).i(-1).b(0).done());
        at(31, new Pk(0x18).var(player).i(0).i(Pk.at(4)).i(0).b(0, 0, 0).done());
        h = history();
        assertEquals(0, h.unusableWorlds());
        assertEquals("riding stopped them", 0, standing(h, 200, 350, 0x12).size());
        recording.close();

        at(170, new Pk(0x1B).i(player).i(MOB).b(0).done());
        at(171, new Pk(0x1B).i(player).i(-1).b(0).done());
        assertEquals("off, and nobody said where", 1, history().unusableWorlds());
    }

    // ---------------- how old it is (review round 1, B1) ----------------

    @Test
    public void timeGoesOnSinceTheLastTimePacket() throws IOException {
        at(0, Pk.time(6000, 1000));
        WorldHistory h = history();
        assertArrayEquals(Pk.time(6200, 1200), last(h, 200, 350, 0x03));
        packets.clear();
        at(100, Pk.time(6000, -1000));
        recording.close();
        h = history();
        long age = 200 - after(100) + 1;
        assertArrayEquals("a sun that stands still", Pk.time(6000 + age, -1000), last(h, 200, 350, 0x03));
    }

    @Test
    public void effectsHaveRunSinceTheyBegan() throws IOException {
        at(5, Pk.mob(MOB, 54, 8, 4, 8));
        at(20, Pk.effect(MOB, 1, 0, 1000), Pk.effect(MOB, 5, 2, 30), Pk.effect(MOB, 10, 0, 32767));
        at(60, Pk.effect(MOB, 1, 1, 90), Pk.effect(MOB, 10, 1, 80));
        WorldHistory h = history();
        long age = 40 - after(20) + 1;
        List<byte[]> at40 = standing(h, 40, 350, 0x1D);
        assertEquals(4, at40.size());
        assertArrayEquals(new int[]{0, (int) (1000 - age)}, duration(at40.get(0)));
        assertArrayEquals(new int[]{2, (int) (30 - age)}, duration(at40.get(1)));
        assertArrayEquals("begun as endless", new int[]{-1, 32767}, duration(at40.get(2)));
        assertArrayEquals(new int[]{0, (int) (32767 - age)}, duration(at40.get(3)));

        age = 80 - after(60) + 1;
        List<byte[]> at80 = standing(h, 80, 350, 0x1D);
        assertEquals(4, at80.size());
        assertArrayEquals("over, but vanilla's client keeps it", new int[]{2, 0}, duration(at80.get(0)));
        assertArrayEquals("the stronger one", new int[]{1, (int) (90 - age)}, duration(at80.get(1)));
        assertArrayEquals("still marked as endless", new int[]{0, 32767}, duration(at80.get(2)));
        assertArrayEquals(new int[]{1, (int) (80 - age)}, duration(at80.get(3)));
    }

    @Test
    public void aTitleOnScreenHasOnlyWhatIsLeftOfItsTime() throws IOException {
        at(50, new Pk(0x45).var(2).i(10).i(300).i(20).done(), new Pk(0x45).var(0).text("a").done());
        WorldHistory h = history();
        assertEquals(0, h.titleTimer(40));
        assertEquals(330 - (200 - after(50) + 1), h.titleTimer(200));
        assertEquals("its times, then its text", 2, standing(h, 200, 390, 0x45).size());
        packets.clear();
        at(50, new Pk(0x45).var(0).text("b").done());
        recording.close();
        h = history();
        assertEquals("100 ticks, over", 0, h.titleTimer(200));
        assertEquals("no text", 1, standing(h, 200, 390, 0x45).size());
    }

    @Test
    public void aTitleAfterOneThatRanOutByItselfHasItsOwnTime() throws IOException {
        at(5, new Pk(0x45).var(2).i(10).i(100).i(20).done(), new Pk(0x45).var(0).text("a").done());
        at(150, new Pk(0x45).var(0).text("b").done());
        WorldHistory h = history();
        assertEquals(130 - (200 - after(150) + 1), h.titleTimer(200));
        assertArrayEquals(new Pk(0x45).var(0).text("b").done(), last(h, 200, 350, 0x45));
    }

    // ---------------- what is handed over ----------------

    @Test
    public void changedBlocksGoBackAndUnchangedOnesAreNotTouched() throws IOException {
        at(30, Pk.block(1, 4, 1, 5 << 4));
        at(250, Pk.block(1, 4, 1, 0), Pk.block(2, 4, 2, 7 << 4));
        at(260, Pk.block(2, 4, 2, 9 << 4));
        WorldHistory h = history();
        assertTrue("no chunk is loaded or unloaded", standing(h, 200, 350, 0x21).isEmpty());
        Cursor c = body(last(h, 200, 350, 0x22));
        assertEquals(0, c.i32());
        assertEquals(0, c.i32());
        assertEquals("two blocks", 2, c.varInt());
        assertEquals(1 << 12 | 1 << 8 | 4, c.u16());
        assertEquals(5 << 4, c.varInt());
        assertEquals(2 << 12 | 2 << 8 | 4, c.u16());
        assertEquals("as it was, not as the second change found it", 0, c.varInt());
        assertTrue("nothing changed since", standing(h, 200, after(249), 0x22).isEmpty());
    }

    /** Code review 1, I1: a ground-up S21 with no section unloads, so an empty chunk comes back as it came, in bulk. */
    @Test
    public void anEmptyChunkIsLoadedAgainAndNotUnloaded() throws IOException {
        at(10, Pk.bulk(3, 3, 0, 0, true));
        at(20, Pk.block(49, 4, 49, 1 << 4));
        at(320, Pk.unload(3, 3));
        WorldHistory h = history();
        assertTrue(standing(h, 200, 350, 0x21).isEmpty());
        assertArrayEquals(Pk.bulk(3, 3, 0, 0, false), last(h, 200, 350, 0x26));
        Cursor c = body(last(h, 200, 350, 0x22));
        assertEquals(3, c.i32());
        assertEquals(3, c.i32());
        assertEquals(1, c.varInt());
    }

    @Test
    public void entitiesOfTheLaterWorldAreRemovedAndThoseOfTheEarlierOneSpawnedWhereTheyWere() throws IOException {
        at(20, Pk.mob(MOB, 54, 8, 4, 8));
        at(30, new Pk(0x18).var(MOB).i(Pk.at(2)).i(Pk.at(4)).i(Pk.at(3)).b(64, 0, 1).done());
        at(210, Pk.destroy(MOB), Pk.mob(9, 54, 8, 4, 8));
        WorldHistory h = history();
        Cursor gone = body(standing(h, 200, 350, 0x13).get(0));
        assertEquals("the recorded player and the later mob", 2, gone.varInt());
        assertEquals(42, gone.varInt());
        assertEquals(9, gone.varInt());
        List<byte[]> mobs = standing(h, 200, 350, 0x0F);
        assertEquals(1, mobs.size());
        Cursor c = body(mobs.get(0));
        assertEquals(MOB, c.varInt());
        c.u8();
        assertEquals(Pk.at(2), c.i32());
        assertEquals(Pk.at(4), c.i32());
        assertEquals(Pk.at(3), c.i32());
        assertEquals("already turned", 64, c.i8());
    }

    /** Vanilla gives an item or orb that comes without a speed a random one; where the server put it, it must stay. */
    @Test
    public void aThingThatCameWithoutASpeedDoesNotHopAgain() throws IOException {
        at(20, new Pk(0x0E).var(9).b(2).i(Pk.at(8)).i(Pk.at(6)).i(Pk.at(8)).b(0, 0).i(0).done(),
                new Pk(0x11).var(10).i(Pk.at(9)).i(Pk.at(6)).i(Pk.at(8)).s(3).done());
        at(40, new Pk(0x18).var(9).i(Pk.at(8.5)).i(Pk.at(4)).i(Pk.at(8)).b(0, 0, 1).done(),
                new Pk(0x18).var(10).i(Pk.at(9.5)).i(Pk.at(4)).i(Pk.at(8)).b(0, 0, 1).done());
        WorldHistory h = history();
        List<byte[]> speeds = standing(h, 200, 350, 0x12);
        assertEquals(2, speeds.size());
        assertArrayEquals(new Pk(0x12).var(9).s(0).s(0).s(0).done(), speeds.get(0));
        assertArrayEquals(new Pk(0x12).var(10).s(0).s(0).s(0).done(), speeds.get(1));
        assertTrue("as it came: nobody has moved it yet", standing(h, 40, 350, 0x12).isEmpty());
    }

    @Test
    public void theLastHundredChatLinesComeInOrderAndNoneOfTheLaterOnes() throws IOException {
        for (int i = 0; i < 150; i++) {
            at(20 + i, Pk.chat("line" + i));
        }
        at(180, new Pk(0x02).text("action bar").b(2).done());
        at(300, Pk.chat("later"));
        WorldHistory h = history();
        List<byte[]> lines = standing(h, 200, 350, 0x02);
        assertEquals(100, lines.size());
        for (int i = 0; i < 100; i++) {
            assertArrayEquals(Pk.chat("line" + (50 + i)), lines.get(i));
        }
    }
}
