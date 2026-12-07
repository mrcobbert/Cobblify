package com.bedwarsqol.stats;

import com.bedwarsqol.feature.HypixelLocationCodec;
import com.bedwarsqol.game.GamePlace;
import com.bedwarsqol.ornithe.ModEvents;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The one Hypixel location reader (PLAN phase 3): each hello sends exactly one register, a location feeds the place
 * tracker and posts {@link ModEvents#LOCATION} once, anything else does nothing, and no other class sends the
 * register. The netty tap, the host guard and the send itself need a live client and are not run here.
 */
public class HypixelLocationWatchTest {

    private static final List<HypixelLocationCodec.Location> POSTED = new ArrayList<HypixelLocationCodec.Location>();

    static {
        ModEvents.LOCATION.register(POSTED::add);
    }

    private final AtomicInteger registers = new AtomicInteger();
    private final Runnable register = registers::incrementAndGet;

    @Before
    public void unmuted() {
        if (PlaybackGate.global().isMuted()) {
            PlaybackGate.global().exit();
        }
        POSTED.clear();
    }

    private static byte[] str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[b.length + 1];
        out[0] = (byte) b.length;
        System.arraycopy(b, 0, out, 1, b.length);
        return out;
    }

    private static byte[] location(String server, String type, String mode, String map) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1); // success
        out.write(1); // version
        write(out, str(server));
        out.write(1);
        write(out, str(type));
        out.write(0); // no lobby name
        out.write(1);
        write(out, str(mode));
        out.write(1);
        write(out, str(map));
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, byte[] b) {
        out.write(b, 0, b.length);
    }

    @Test
    public void eachHelloSendsExactlyOneRegister() {
        Object world = new Object();
        HypixelLocationWatch.onClientTick(world);
        HypixelLocationWatch.onPayload(HypixelLocationCodec.HELLO_CHANNEL, new byte[0], world, register);
        assertEquals(1, registers.get());
        assertTrue("a hello is not a location", POSTED.isEmpty());
        assertSame(GamePlace.NONE, HypixelLocationWatch.place(world));
        HypixelLocationWatch.onPayload(HypixelLocationCodec.HELLO_CHANNEL, new byte[0], world, register);
        assertEquals("one register per hello", 2, registers.get());
    }

    @Test
    public void aLocationFeedsThePlaceAndIsPostedOnce() {
        Object world = new Object();
        HypixelLocationWatch.onClientTick(world);
        HypixelLocationWatch.onPayload(HypixelLocationCodec.LOCATION_CHANNEL,
                location("mini9B", "BEDWARS", "BEDWARS_FOUR_FOUR", "Aquarium"), world, register);
        assertEquals("a location sends no register", 0, registers.get());
        assertEquals(1, POSTED.size());
        assertEquals("BEDWARS_FOUR_FOUR", POSTED.get(0).mode);
        assertEquals("Aquarium", POSTED.get(0).map);
        GamePlace p = HypixelLocationWatch.place(world);
        assertTrue(p.isType("BEDWARS"));
        assertEquals("BEDWARS_FOUR_FOUR", p.mode());
        assertEquals("Aquarium", p.map());

        Object next = new Object();
        HypixelLocationWatch.onClientTick(next);
        assertSame("a world change clears the place", GamePlace.NONE, HypixelLocationWatch.place(next));
        assertSame(GamePlace.NONE, HypixelLocationWatch.place(world));
    }

    @Test
    public void aMalformedLocationOrAnotherChannelDoesNothing() {
        Object world = new Object();
        HypixelLocationWatch.onClientTick(world);
        HypixelLocationWatch.onPayload(HypixelLocationCodec.LOCATION_CHANNEL,
                location("mini9B", "BEDWARS", "BEDWARS_FOUR_FOUR", "Aquarium"), world, register);
        GamePlace before = HypixelLocationWatch.place(world);
        POSTED.clear();

        HypixelLocationWatch.onPayload(HypixelLocationCodec.LOCATION_CHANNEL, new byte[]{1}, world, register);
        HypixelLocationWatch.onPayload(HypixelLocationCodec.LOCATION_CHANNEL, new byte[]{0, 3}, world, register);
        HypixelLocationWatch.onPayload("hypixel:party_info", new byte[]{1, 2, 3}, world, register);
        HypixelLocationWatch.onPayload(null, null, world, register);
        assertEquals(0, registers.get());
        assertTrue(POSTED.isEmpty());
        assertSame(before, HypixelLocationWatch.place(world));
    }

    @Test
    public void aReadInANewWorldBeforeItsTickDoesNotSeeTheOldPlace() {
        // Code review I1: Duels in world A, then a switch to world B and a read there before B's first client tick.
        Object a = new Object();
        Object b = new Object();
        HypixelLocationWatch.onClientTick(a);
        HypixelLocationWatch.onPayload(HypixelLocationCodec.LOCATION_CHANNEL,
                location("mini104B", "DUELS", "DUELS_UHC_DUEL", "Arena"), a, register);
        assertTrue(HypixelLocationWatch.place(a).isType("DUELS"));
        assertSame(GamePlace.NONE, HypixelLocationWatch.place(b));
        assertSame("not brought back for the old world either", GamePlace.NONE, HypixelLocationWatch.place(a));
    }

    // ----- the single sender, read from the sources -----

    private static File root(String fromProject, String fromRepo, String probe) {
        for (String p : new String[]{fromProject, fromRepo}) {
            File f = new File(p);
            if (new File(f, probe).isFile()) {
                return f;
            }
        }
        throw new AssertionError(fromRepo + " not found from " + new File(".").getAbsolutePath());
    }

    private static void collect(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collect(k, out);
            else if (k.getName().endsWith(".java")) out.add(k);
        }
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static int count(String src, String regex) {
        Matcher m = Pattern.compile(regex).matcher(src);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    @Test
    public void onlyThisWatchSendsTheRegister() throws IOException {
        File ornithe = root("src/main/java", "ornithe/src/main/java", "com/bedwarsqol/ornithe/ModEvents.java");
        File common = root("../common/src/main/java", "common/src/main/java",
                "com/bedwarsqol/feature/HypixelLocationCodec.java");
        Set<String> naming = new TreeSet<String>();
        String watch = null;
        for (File r : new File[]{ornithe, common}) {
            List<File> files = new ArrayList<File>();
            collect(new File(r, "com/bedwarsqol"), files);
            assertTrue("sources under " + r, !files.isEmpty());
            for (File f : files) {
                String rel = new File(r, "com/bedwarsqol").toURI().relativize(f.toURI()).getPath();
                String src = read(f);
                if (rel.equals("feature/HypixelLocationCodec.java")) continue; // where the channel is defined
                if (count(src, "\\bREGISTER_CHANNEL\\b|\\bregisterPayload\\s*\\(|\"hypixel:register\"") > 0) {
                    naming.add(rel);
                }
                if (rel.equals("stats/HypixelLocationWatch.java")) watch = src;
            }
        }
        Set<String> expected = new TreeSet<String>();
        expected.add("stats/HypixelLocationWatch.java");
        assertEquals("the classes that send hypixel:register", expected, naming);
        assertEquals("one custom payload send in the watch", 1, count(watch, "\\bnew\\s+C17PacketCustomPayload\\s*\\("));
        assertTrue("sent only on the exact Hypixel host", watch.contains("HypixelContext.isOnHypixel()"));
        assertTrue("sent only on an open channel", watch.contains(".isChannelOpen()"));
    }
}
