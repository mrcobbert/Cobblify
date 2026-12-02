package com.bedwarsqol.feature.chat;

import java.util.regex.Pattern;

/**
 * The text of every Cobblify Chat line (TASK C7; PLAN 2026-12-01 "ChatLines", Amendments 8 and 29). A line is a
 * fixed prefix, the server's verified name and the message as plain text: the client removes formatting codes and
 * control characters again (the relay already did) and puts line breaks back to spaces. Lines are plain strings; the
 * platform prints them as text components with no click or hover events.
 */
public final class ChatLines {

    private static final String PARTY = "§3Cobblify §9Party §8> §7";
    private static final String GLOBAL = "§3Cobblify §bGlobal §8> §7";
    private static final String SAYS = "§f: ";

    public static final String OFFLINE = "§cNot sent: Cobblify chat is offline.";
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
    /** The section sign, C0/C1 controls, DEL, zero-width and bidi controls, as the relay strips them. */
    private static final Pattern STRIP = Pattern.compile(
            "[§\\u0000-\\u001f\\u007f-\\u009f\\u061c\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private ChatLines() {}

    /** {@code §3Cobblify §9Party §8> §7<name>§f: <text>}. */
    public static String party(String name, String text) {
        return PARTY + plain(name) + SAYS + plain(text);
    }

    /** {@code §3Cobblify §bGlobal §8> §7<name>§f: <text>}. */
    public static String global(String name, String text) {
        return GLOBAL + plain(name) + SAYS + plain(text);
    }

    public static String line(ChatProtocol.Channel ch, String name, String text) {
        return ch == ChatProtocol.Channel.GLOBAL ? global(name, text) : party(name, text);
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
     * {@code text} as plain chat text: control whitespace becomes a space, the section sign and other control,
     * zero-width and bidi characters go, whitespace runs collapse, ends are trimmed. Null gives "".
     */
    public static String plain(String text) {
        if (text == null) {
            return "";
        }
        String s = CONTROL_WHITESPACE.matcher(text).replaceAll(" ");
        s = STRIP.matcher(s).replaceAll("");
        return SPACES.matcher(s).replaceAll(" ").trim();
    }
}
