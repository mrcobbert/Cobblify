package com.bedwarsqol.game;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * TASK A8, the file side of the Duels trail: {@link BoundedLog} opens lazily, starts over when the file it finds is
 * past the cap, stops after the cap in one process, never throws, and owes nothing to {@code DiagLog} (whose own file
 * may already be full in the same folder). Every test works in a temporary folder, never the real
 * {@code ~/.cobblify}.
 */
public class BoundedLogTest {

    private static final String TS = "\\d\\d:\\d\\d:\\d\\d\\.\\d\\d\\d ";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static List<String> read(File f) throws IOException {
        return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
    }

    private static void fill(File f, long bytes) throws IOException {
        byte[] line = "old old old old old old old old old old old old old old old\n".getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = new FileOutputStream(f)) {
            long n = 0;
            while (n < bytes) {
                out.write(line);
                n += line.length;
            }
        }
    }

    @Test
    public void theCapIsHalfAMegabyte() {
        assertEquals(512L * 1024L, BoundedLog.CAP_BYTES);
    }

    @Test
    public void nothingIsCreatedBeforeTheFirstLine() throws IOException {
        File dir = new File(tmp.getRoot(), "sub");
        File f = new File(dir, "duels-probe.log");
        BoundedLog log = new BoundedLog(f, "duels: session test");
        assertFalse(dir.exists());
        log.log("duels: first");
        assertTrue(f.isFile());
        List<String> lines = read(f);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0), lines.get(0).matches(TS + "duels: session test \\d{4}-\\d\\d-\\d\\d"));
        assertTrue(lines.get(1), lines.get(1).matches(TS + "duels: first"));
    }

    @Test
    public void linesLandInOrderEachTimestamped() throws IOException {
        File f = tmp.newFile("a.log");
        assertTrue(f.delete());
        BoundedLog log = new BoundedLog(f, null);
        log.log("one");
        log.log("two \u00e9");
        log.log("three");
        List<String> lines = read(f);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).matches(TS + "one"));
        assertTrue(lines.get(1).matches(TS + "two \u00e9"));
        assertTrue(lines.get(2).matches(TS + "three"));
    }

    @Test
    public void aFileUnderTheCapIsAppendedTo() throws IOException {
        File f = tmp.newFile("b.log");
        Files.write(f.toPath(), "kept from last time\n".getBytes(StandardCharsets.UTF_8));
        new BoundedLog(f, null).log("new");
        List<String> lines = read(f);
        assertEquals("kept from last time", lines.get(0));
        assertTrue(lines.get(1).matches(TS + "new"));
    }

    @Test
    public void aFileOverTheCapIsReplacedByAFreshOne() throws IOException {
        File f = tmp.newFile("c.log");
        fill(f, BoundedLog.CAP_BYTES + 100);
        assertTrue(f.length() > BoundedLog.CAP_BYTES);
        new BoundedLog(f, null).log("fresh");
        List<String> lines = read(f);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).matches(TS + "fresh"));
    }

    @Test
    public void writingStopsAfterTheCapInOneProcess() throws IOException {
        File f = tmp.newFile("d.log");
        assertTrue(f.delete());
        BoundedLog log = new BoundedLog(f, null, 1000);
        for (int i = 0; i < 200; i++) log.log("line " + i);
        long len = f.length();
        List<String> lines = read(f);
        String last = lines.get(lines.size() - 1);
        assertTrue(last, last.matches(TS + "\\.\\.\\. capped at 1000 bytes"));
        assertTrue("stopped near the cap: " + len, len >= 1000 && len < 1100);
        log.log("after the cap");
        assertEquals(len, f.length());

        // The next process (a new log on the same, now full, file) starts over.
        new BoundedLog(f, null, 1000).log("next launch");
        List<String> again = read(f);
        assertEquals(1, again.size());
        assertTrue(again.get(0).matches(TS + "next launch"));
    }

    @Test
    public void theDefaultCapStopsAtHalfAMegabyte() throws IOException {
        File f = tmp.newFile("e.log");
        assertTrue(f.delete());
        BoundedLog log = new BoundedLog(f, null);
        char[] body = new char[1000];
        Arrays.fill(body, 'x');
        String line = new String(body);
        for (int i = 0; i < 1000; i++) log.log(line);
        long len = f.length();
        assertTrue("capped: " + len, len >= BoundedLog.CAP_BYTES && len < BoundedLog.CAP_BYTES + 2000);
        log.log(line);
        assertEquals(len, f.length());
    }

    @Test
    public void linesStillLandWhenAFullDiagLogSitsInTheSameFolder() throws IOException {
        File dir = tmp.newFolder(".cobblify");
        File diag = new File(dir, "chat-diag.log");
        fill(diag, 1024L * 1024L + 4096L); // past DiagLog's own 1 MB cap
        long diagLen = diag.length();
        File f = new File(dir, "duels-probe.log");
        BoundedLog log = new BoundedLog(f, "duels: session test");
        log.log("duels: loc w1 +0.0s server=\"mini1A\" type=\"DUELS\" lobby=null mode=null map=null");
        log.log("duels: chat w1 +1.0s raw=\"hi\" plain=\"hi\"");
        List<String> lines = read(f);
        assertEquals(3, lines.size());
        assertTrue(lines.get(2).endsWith("duels: chat w1 +1.0s raw=\"hi\" plain=\"hi\""));
        assertEquals("the chat log is left alone", diagLen, diag.length());
    }

    @Test
    public void anUnwritablePathIsSilent() throws IOException {
        File blocker = tmp.newFile("not-a-dir");
        BoundedLog log = new BoundedLog(new File(blocker, "duels-probe.log"), "duels: session test");
        log.log("a");
        log.log("b");
        assertTrue(blocker.isFile());
        assertEquals(0L, blocker.length());
    }

    @Test
    public void linesFromSeveralThreadsStayWhole() throws Exception {
        File f = tmp.newFile("g.log");
        assertTrue(f.delete());
        final BoundedLog log = new BoundedLog(f, null);
        List<Thread> threads = new ArrayList<Thread>();
        for (int t = 0; t < 4; t++) {
            final int id = t;
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (int i = 0; i < 250; i++) log.log("thread " + id + " line " + i + " end");
                }
            });
            threads.add(th);
            th.start();
        }
        for (Thread th : threads) th.join();
        List<String> lines = read(f);
        assertEquals(1000, lines.size());
        for (String l : lines) assertTrue(l, l.matches(TS + "thread \\d line \\d+ end"));
    }
}
