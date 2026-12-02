package com.bedwarsqol.feature.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code /cobblify chat …} arguments (TASK C10 client half; PLAN 2026-12-01 Amendment 21): {@code whoami},
 * {@code ban <name> [hours]}, {@code unban <name>} and {@code kill on|off}. Owner commands become admin frames; the
 * relay decides who is an owner and answers {@code {t:"admin"}} ({@link #reply}) or, for anyone else,
 * {@code {t:"err",code:"notowner"}} (rendered by {@link ChatSendTracker#onErr} as "Not allowed.").
 */
public final class ChatAdminArgs {

    public static final String USAGE =
            "§7Usage: /cobblify chat whoami | ban <name> [hours] | unban <name> | kill on|off";
    public static final String HOURS = "§cHours must be a whole number from 1 to " + ChatProtocol.MAX_BAN_HOURS
            + ".";

    /** What the arguments ask for. */
    public enum Kind {
        /** Print the own UUID (no server needed). */
        WHOAMI,
        /** Send {@link Parsed#frame} to the relay. */
        SEND,
        /** Print {@link Parsed#error}. */
        ERROR
    }

    /** The parse result. Exactly one of {@code frame} (SEND) and {@code error} (ERROR) is set, neither for WHOAMI. */
    public static final class Parsed {
        public final Kind kind;
        public final String frame;
        public final String error;

        private Parsed(Kind kind, String frame, String error) {
            this.kind = kind;
            this.frame = frame;
            this.error = error;
        }

        static Parsed send(String frame) {
            return new Parsed(Kind.SEND, frame, null);
        }

        static Parsed error(String error) {
            return new Parsed(Kind.ERROR, null, error);
        }
    }

    private static final Parsed WHOAMI = new Parsed(Kind.WHOAMI, null, null);

    private ChatAdminArgs() {}

    /** {@code args} are the words after {@code chat}. Subcommands and on/off are case-insensitive. */
    public static Parsed parse(String[] args) {
        if (args == null || args.length == 0) {
            return Parsed.error(USAGE);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "whoami":
                return args.length == 1 ? WHOAMI : Parsed.error(USAGE);
            case "ban": {
                if (args.length < 2 || args.length > 3) {
                    return Parsed.error(USAGE);
                }
                if (!ChatProtocol.validName(args[1])) {
                    return Parsed.error(notAName(args[1]));
                }
                Integer hours = null;
                if (args.length == 3) {
                    hours = hours(args[2]);
                    if (hours == null) {
                        return Parsed.error(HOURS);
                    }
                }
                return Parsed.send(ChatProtocol.adminBan(args[1], hours));
            }
            case "unban":
                if (args.length != 2) {
                    return Parsed.error(USAGE);
                }
                if (!ChatProtocol.validName(args[1])) {
                    return Parsed.error(notAName(args[1]));
                }
                return Parsed.send(ChatProtocol.adminUnban(args[1]));
            case "kill": {
                if (args.length != 2) {
                    return Parsed.error(USAGE);
                }
                String v = args[1].toLowerCase(Locale.ROOT);
                if (v.equals("on") || v.equals("off")) {
                    return Parsed.send(ChatProtocol.adminKill(v.equals("on")));
                }
                return Parsed.error(USAGE);
            }
            default:
                return Parsed.error(USAGE);
        }
    }

    /** {@code whoami}: the UUID in both forms (the owner list takes either), or a red line when it is unknown. */
    public static List<String> whoami(String uuid) {
        List<String> out = new ArrayList<String>();
        String plain = ChatProtocol.normalizeUuid(uuid);
        if (plain == null) {
            out.add("§cYour UUID is not known yet.");
            return out;
        }
        out.add("§7Your UUID: §f" + plain);
        out.add("§7Dashed: §f" + ChatProtocol.dashed(plain));
        return out;
    }

    /** The line for an owner command's answer ({@code {t:"admin"}}), or null for any other frame. */
    public static String reply(ChatProtocol.Frame frame) {
        if (!(frame instanceof ChatProtocol.Admin)) {
            return null;
        }
        ChatProtocol.Admin a = (ChatProtocol.Admin) frame;
        return ChatLines.admin(a.ok, a.text);
    }

    private static String notAName(String s) {
        return "§cNot a Minecraft name: " + ChatLines.plain(s);
    }

    private static Integer hours(String s) {
        if (s == null || !s.matches("[0-9]{1,4}")) {
            return null;
        }
        int h = Integer.parseInt(s);
        return h >= 1 && h <= ChatProtocol.MAX_BAN_HOURS ? h : null;
    }
}
