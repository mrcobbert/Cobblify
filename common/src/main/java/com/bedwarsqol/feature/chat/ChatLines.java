package com.bedwarsqol.feature.chat;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * The text of every Cobblify Chat line (TASK C7; PLAN 2026-12-01 "ChatLines", Amendments 8 and 29). A line is a
 * fixed prefix, the server's verified name and the message as plain text: the client removes formatting codes,
 * control and invisible characters again (the relay already did) and puts line breaks back to spaces. Global text also
 * keeps only the relay's Global allow-list, so the own echo shows what the relay delivered. Lines are plain strings;
 * the platform prints them as text components with no click or hover events.
 */
public final class ChatLines {

    private static final String PARTY = "§3Cobblify §9Party §8> §7";
    private static final String GLOBAL = "§3Cobblify §bGlobal §8> §7";
    private static final String SAYS = "§f: ";

    public static final String OFFLINE = "§cNot sent: Cobblify chat is offline.";
    /** No link yet and nothing has failed: the first sign-in of the session is still under way. */
    public static final String CONNECTING = "§7Not sent: Cobblify chat is still connecting, try again in a few seconds.";
    public static final String PARTY_OFF = "§7Party Chat is off (Settings, Cobblify Chat).";
    public static final String GLOBAL_OFF = "§7Global Chat is off (Settings, Cobblify Chat).";
    /** Close 4003, {@code /ws} 403, or tickets refused again and again: stopped for this session. */
    public static final String UNAVAILABLE = "§cCobblify chat is unavailable right now.";
    /** Close 4009: a newer connection for this account took over. */
    public static final String OTHER_GAME = "§7Cobblify chat is open in another game.";
    /** {@code /auth/finish} 403, or an id-less {@code err banned}. */
    public static final String BANNED = "§cYou are banned from Cobblify chat.";
    /** Mojang refused the join (authlib: invalid credentials, migrated, banned, no privileges). */
    public static final String ACCOUNT = "§cCobblify chat could not verify your Minecraft account.";
    /** A party message that reached nobody (at most once a minute). */
    public static final String NO_PARTYMATES = "§7No partymate with Cobblify Chat on got that.";
    public static final String TIMEOUT = "§cNot sent: no reply from Cobblify chat.";
    /** A message over {@link ChatProtocol#MAX_TEXT_CHARS}, refused before it is sent. */
    public static final String TOO_LONG = "§cNot sent: at most " + ChatProtocol.MAX_TEXT_CHARS + " characters.";
    public static final String NOT_ALLOWED = "§cNot allowed.";
    private static final String NOT_SENT = "§cNot sent.";

    /** Control whitespace (tab, LF, VT, FF, CR, NEL) becomes a space, as on the relay. */
    private static final Pattern CONTROL_WHITESPACE = Pattern.compile("[\\t\\n\\u000b\\f\\r\\u0085]");
    /**
     * BMP code points removed on both channels, as the relay's {@code clean()} removes them (inclusive pairs): the
     * section sign, C0/C1 controls and DEL, lone surrogates, and every Default_Ignorable_Code_Point (zero-width and
     * bidi controls, variation selectors, fillers). Every code point above U+FFFF goes too: Minecraft 1.8.9 draws a
     * surrogate at width 0, so an emoji or a tag character inside a word would vanish on screen. Same list as the
     * shared fixture's {@code cleaning.removedBmp} ({@code server/chat-worker/test/fixtures/frames.json}).
     */
    private static final int[] REMOVED_BMP = {
        0x0000, 0x0008, 0x000E, 0x001F, 0x007F, 0x0084, 0x0086, 0x009F, 0x00A7, 0x00A7, 0x00AD, 0x00AD,
        0x034F, 0x034F, 0x061C, 0x061C, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180F, 0x200B, 0x200F,
        0x202A, 0x202E, 0x2060, 0x206F, 0x3164, 0x3164, 0xD800, 0xDFFF, 0xFE00, 0xFE0F, 0xFEFF, 0xFEFF,
        0xFFA0, 0xFFA0, 0xFFF0, 0xFFF8,
    };
    /**
     * What Global keeps (inclusive pairs), as the relay: printable ASCII, Latin-1 Supplement and Latin Extended-A,
     * without the section sign and U+00AD. Each has a nonzero width in the 1.8.9 font ({@code glyph_sizes.bin} from
     * the 1.8.9 client jar; ASCII from the default font). The fixture's {@code cleaning.globalAllow}.
     */
    private static final int[] GLOBAL_ALLOW = {0x0020, 0x007E, 0x00A1, 0x00A6, 0x00A8, 0x00AC, 0x00AE, 0x017F};
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private ChatLines() {}

    /** {@code §3Cobblify §9Party §8> §7<name>§f: <text>}. */
    public static String party(String name, String text) {
        return PARTY + plain(name) + SAYS + plain(text);
    }

    /** {@code §3Cobblify §bGlobal §8> §7<name>§f: <text>}, the text as {@link #globalText}. */
    public static String global(String name, String text) {
        return GLOBAL + plain(name) + SAYS + globalText(text);
    }

    public static String line(ChatProtocol.Channel ch, String name, String text) {
        return ch == ChatProtocol.Channel.GLOBAL ? global(name, text) : party(name, text);
    }

    /** The channel's name as its lines show it: {@code §3Cobblify §9Party} or {@code §3Cobblify §bGlobal}. */
    public static String channelTag(ChatProtocol.Channel ch) {
        return ch == ChatProtocol.Channel.GLOBAL ? "§3Cobblify §bGlobal" : "§3Cobblify §9Party";
    }

    /** A bare {@code /cp} or {@code /cg} locked typed chat to the channel. */
    public static String channelJoined(ChatProtocol.Channel ch) {
        return "§7You are now in the " + channelTag(ch) + " §7channel. §f" + command(ch) + " §7again to leave.";
    }

    /** The lock was left with the same bare command. */
    public static String channelLeft(ChatProtocol.Channel ch) {
        return "§7You left the " + channelTag(ch) + " §7channel.";
    }

    private static String command(ChatProtocol.Channel ch) {
        return ch == ChatProtocol.Channel.GLOBAL ? "/cg" : "/cp";
    }

    /** {@code §cNot sent: <reason>}. */
    public static String notSent(String reason) {
        return "§cNot sent: " + reason;
    }

    /** An owner command's reply: green when it worked, red when refused. */
    public static String admin(boolean ok, String text) {
        return (ok ? "§a" : "§c") + "Cobblify chat: " + plain(text);
    }

    /** The notice for an {@code err} code; an unknown code gives a plain "Not sent.". */
    public static String errorNotice(String code) {
        if (code == null) {
            return NOT_SENT;
        }
        switch (code) {
            case "rate":
                return notSent("slow down a little.");
            case "link":
                return notSent("links are not allowed in Global Chat.");
            case "filter":
                return notSent("blocked by the Global Chat filter.");
            case "banned":
                return BANNED;
            case "off":
                return notSent("Global Chat is off (Settings, Cobblify Chat).");
            case "bad":
                return notSent("the message is empty or too long.");
            case "notowner":
                return NOT_ALLOWED;
            case "offline-target":
                return notSent("that player is offline.");
            default:
                return NOT_SENT;
        }
    }

    /**
     * {@code text} as plain chat text: control whitespace becomes a space, the section sign and every other character
     * the relay removes on both channels goes ({@link #REMOVED_BMP}, and everything above U+FFFF), whitespace runs
     * collapse, ends are trimmed. Any script stays. Null gives "".
     */
    public static String plain(String text) {
        return tidy(text, false);
    }

    /**
     * {@code text} as the relay delivers it on Global: NFKC, then {@link #plain}'s removals, then only characters
     * {@link #globalAllows} keeps, then whitespace runs collapse and ends are trimmed. Null gives "".
     */
    public static String globalText(String text) {
        return tidy(text == null ? null : Normalizer.normalize(text, Normalizer.Form.NFKC), true);
    }

    /** True for a code point Global keeps: printable ASCII, Latin-1 Supplement, Latin Extended-A (see the list). */
    static boolean globalAllows(int codePoint) {
        return inPairs(GLOBAL_ALLOW, codePoint);
    }

    private static boolean removed(int codePoint) {
        return codePoint > 0xFFFF || inPairs(REMOVED_BMP, codePoint);
    }

    private static boolean inPairs(int[] pairs, int codePoint) {
        for (int i = 0; i < pairs.length; i += 2) {
            if (codePoint >= pairs[i] && codePoint <= pairs[i + 1]) {
                return true;
            }
        }
        return false;
    }

    private static String tidy(String text, boolean global) {
        if (text == null) {
            return "";
        }
        String s = CONTROL_WHITESPACE.matcher(text).replaceAll(" ");
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i); // a lone surrogate comes back as itself
            i += Character.charCount(cp);
            if (!removed(cp) && (!global || globalAllows(cp))) {
                out.appendCodePoint(cp);
            }
        }
        return SPACES.matcher(out).replaceAll(" ").trim();
    }
}
