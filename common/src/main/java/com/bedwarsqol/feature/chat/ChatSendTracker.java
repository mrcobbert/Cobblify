package com.bedwarsqol.feature.chat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What happened to each {@code /cp} and {@code /cg} message (TASK C7; PLAN 2026-12-01 "ChatSendTracker"). Each send
 * gets an id; its outcome is a list of lines to print:
 * <ul>
 *   <li>{@code ack} with {@code n > 0}: the own echo;</li>
 *   <li>{@code ack} with {@code n = 0} on Party: the echo plus a grey hint, at most once per {@link #HINT_EVERY_MS};</li>
 *   <li>{@code err}: the notice for its code, with or without an id (an id-less {@code notowner} is the answer to an
 *       owner command);</li>
 *   <li>no answer within {@link #ACK_TIMEOUT_MS}: "Not sent" ({@link #expire}). A late answer is then dropped.</li>
 * </ul>
 * The echo is the text as sent, made plain; the relay may tidy whitespace further for the recipients. Client-thread
 * state.
 */
public final class ChatSendTracker {

    public static final long ACK_TIMEOUT_MS = 3_000L;
    public static final long HINT_EVERY_MS = 60_000L;

    /** A frame to send, and its id. */
    public static final class Sent {
        public final int id;
        /** The {@code say} frame's JSON text. */
        public final String frame;

        Sent(int id, String frame) {
            this.id = id;
            this.frame = frame;
        }
    }

    private static final class Pending {
        final ChatProtocol.Channel channel;
        final String text;
        final long sentAt;

        Pending(ChatProtocol.Channel channel, String text, long sentAt) {
            this.channel = channel;
            this.text = text;
            this.sentAt = sentAt;
        }
    }

    private final Map<Integer, Pending> pending = new LinkedHashMap<Integer, Pending>();
    private int nextId;
    private boolean hinted;
    private long hintAt;

    public ChatSendTracker() {
        this(1);
    }

    /** Starting at {@code firstId} (tests of the wrap). */
    ChatSendTracker(int firstId) {
        this.nextId = Math.max(1, firstId);
    }

    /** A new message: its id and {@code say} frame, or null when it cannot be a frame (nothing is tracked then). */
    public Sent send(ChatProtocol.Channel channel, String text, long now) {
        int id = nextId;
        String frame = ChatProtocol.say(channel, id, text);
        if (frame == null) {
            return null;
        }
        nextId = id == Integer.MAX_VALUE ? 1 : id + 1;
        pending.put(id, new Pending(channel, text, now));
        return new Sent(id, frame);
    }

    /** An {@code ack}. {@code selfName} is the name from the socket's {@code welcome}. */
    public List<String> onAck(int id, int n, String selfName, long now) {
        Pending p = pending.remove(id);
        if (p == null) {
            return Collections.emptyList();
        }
        String name = ChatProtocol.validName(selfName) ? selfName : "You";
        String echo = ChatLines.line(p.channel, name, p.text);
        if (n == 0 && p.channel == ChatProtocol.Channel.PARTY && (!hinted || now - hintAt >= HINT_EVERY_MS)) {
            hinted = true;
            hintAt = now;
            return Arrays.asList(echo, ChatLines.NO_PARTYMATES);
        }
        return Collections.singletonList(echo);
    }

    /** An {@code err}; {@code id} null when the error is not about a message. */
    public List<String> onErr(Integer id, String code) {
        if (id != null && pending.remove(id) == null) {
            return Collections.emptyList();
        }
        return Collections.singletonList(ChatLines.errorNotice(code));
    }

    /** "Not sent" for every message without an answer after {@link #ACK_TIMEOUT_MS}. */
    public List<String> expire(long now) {
        List<String> out = null;
        for (Iterator<Pending> i = pending.values().iterator(); i.hasNext(); ) {
            Pending p = i.next();
            if (now - p.sentAt >= ACK_TIMEOUT_MS) {
                i.remove();
                if (out == null) {
                    out = new ArrayList<String>();
                }
                out.add(ChatLines.TIMEOUT);
            }
        }
        return out == null ? Collections.<String>emptyList() : out;
    }

    /** Messages still waiting for an answer. */
    public int pending() {
        return pending.size();
    }
}
