package com.bedwarsqol.feature.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

/**
 * Cobblify Chat lines that arrive while there is no player to print them on (PLAN 2026-12-01 Amendment 29): at most
 * {@link #MAX_LINES} are kept (the oldest go first), each for at most {@link #MAX_AGE_MS}, and they print in order
 * once a player exists. Pure: the caller passes the time (any monotonic milliseconds). Client-thread state.
 */
public final class ChatLineBuffer {

    public static final int MAX_LINES = 20;
    public static final long MAX_AGE_MS = 10_000L;

    private static final class Line {
        final String text;
        final long at;

        Line(String text, long at) {
            this.text = text;
            this.at = at;
        }
    }

    private final Deque<Line> lines = new ArrayDeque<Line>();

    /** Keeps {@code line} (null is ignored). */
    public void add(String line, long now) {
        if (line == null) {
            return;
        }
        lines.addLast(new Line(line, now));
        while (lines.size() > MAX_LINES) {
            lines.removeFirst();
        }
    }

    /**
     * Drops lines older than {@link #MAX_AGE_MS}; then, when {@code canPrint}, returns the rest in order and forgets
     * them. Otherwise returns nothing and keeps them.
     */
    public List<String> drain(long now, boolean canPrint) {
        while (!lines.isEmpty() && now - lines.peekFirst().at > MAX_AGE_MS) {
            lines.removeFirst();
        }
        if (!canPrint || lines.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(lines.size());
        for (Line l : lines) {
            out.add(l.text);
        }
        lines.clear();
        return out;
    }

    public int size() {
        return lines.size();
    }
}
