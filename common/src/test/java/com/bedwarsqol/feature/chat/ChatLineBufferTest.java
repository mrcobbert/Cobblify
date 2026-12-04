package com.bedwarsqol.feature.chat;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * Lines that arrive while there is no player to print them on (PLAN 2026-12-01 Amendment 29): kept, at most 20 and
 * at most 10 s, then printed in order once a player exists.
 */
public class ChatLineBufferTest {

    private static final List<String> NOTHING = Collections.<String>emptyList();

    @Test
    public void linesPrintAtOnceWhenThereIsAPlayer() {
        ChatLineBuffer b = new ChatLineBuffer();
        b.add("a", 0);
        assertEquals(Collections.singletonList("a"), b.drain(0, true));
        assertEquals(NOTHING, b.drain(1, true));
        assertEquals(0, b.size());
    }

    @Test
    public void linesWaitForAPlayerAndPrintInOrder() {
        ChatLineBuffer b = new ChatLineBuffer();
        b.add("a", 0);
        b.add("b", 100);
        assertEquals(NOTHING, b.drain(200, false));
        assertEquals(2, b.size());
        assertEquals(Arrays.asList("a", "b"), b.drain(300, true));
        assertEquals(0, b.size());
    }

    @Test
    public void atMostTwentyAreKeptAndTheOldestGoFirst() {
        ChatLineBuffer b = new ChatLineBuffer();
        for (int i = 0; i < 25; i++) {
            b.add("l" + i, i);
        }
        assertEquals(ChatLineBuffer.MAX_LINES, b.size());
        List<String> out = b.drain(30, true);
        assertEquals(20, out.size());
        assertEquals("l5", out.get(0));
        assertEquals("l24", out.get(19));
    }

    @Test
    public void linesOlderThanTenSecondsAreDropped() {
        ChatLineBuffer b = new ChatLineBuffer();
        b.add("old", 0);
        b.add("new", 5_000);
        assertEquals(NOTHING, b.drain(ChatLineBuffer.MAX_AGE_MS, false));
        assertEquals("exactly 10 s old is still kept", 2, b.size());
        assertEquals(Collections.singletonList("new"), b.drain(ChatLineBuffer.MAX_AGE_MS + 1, true));
    }

    @Test
    public void expiredLinesAreDroppedEvenWithoutAPlayer() {
        ChatLineBuffer b = new ChatLineBuffer();
        b.add("old", 0);
        assertEquals(NOTHING, b.drain(20_000, false));
        assertEquals(0, b.size());
    }

    @Test
    public void nullLinesAreIgnored() {
        ChatLineBuffer b = new ChatLineBuffer();
        b.add(null, 0);
        assertEquals(0, b.size());
    }
}
