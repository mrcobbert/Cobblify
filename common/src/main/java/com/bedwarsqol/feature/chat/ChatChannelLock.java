package com.bedwarsqol.feature.chat;

import java.util.Locale;

/**
 * The Cobblify channel typed chat is locked to, like Hypixel's {@code /chat p}. A bare {@code /cp} or {@code /cg}
 * locks its channel ({@link #toggle}); the same command again leaves it, the other one switches. While locked, a
 * typed line that is not a command goes to that channel ({@link #route}); every slash command passes through, and
 * {@code /chat ...} (Hypixel's own channel switch) also leaves the lock, because the player asked for a Hypixel
 * channel. {@link #reset} on a new server connection. Pure; the field is volatile so the reset may come from the
 * network thread.
 */
public final class ChatChannelLock {

    private volatile ChatProtocol.Channel locked;

    /** The locked channel, or null for normal chat. */
    public ChatProtocol.Channel locked() {
        return locked;
    }

    /**
     * A bare {@code /cp} or {@code /cg}: the line to print. {@code channelOn} is that channel's setting; with it off
     * nothing locks and the line says where to turn it on.
     */
    public String toggle(ChatProtocol.Channel channel, boolean channelOn) {
        if (locked == channel) {
            locked = null;
            return ChatLines.channelLeft(channel);
        }
        if (!channelOn) {
            return channel == ChatProtocol.Channel.GLOBAL ? ChatLines.GLOBAL_OFF : ChatLines.PARTY_OFF;
        }
        locked = channel;
        return ChatLines.channelJoined(channel);
    }

    /**
     * Where a submitted chat line goes: the locked channel for plain text, null (let it through) with no lock, for a
     * blank line and for any slash command. {@code /chat} with or without arguments also leaves the lock.
     */
    public ChatProtocol.Channel route(String line) {
        ChatProtocol.Channel ch = locked;
        if (ch == null || line == null) {
            return null;
        }
        String t = line.trim();
        if (t.isEmpty()) {
            return null;
        }
        if (t.startsWith("/")) {
            String lower = t.toLowerCase(Locale.ROOT);
            if (lower.equals("/chat") || lower.startsWith("/chat ")) {
                locked = null;
            }
            return null;
        }
        return ch;
    }

    /** Back to normal chat (a new server connection, or the channel was turned off). */
    public void reset() {
        locked = null;
    }
}
