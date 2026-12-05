package com.bedwarsqol.feature;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies one colour-stripped Hypixel Bedwars line for the session tally, from the LOCAL
 * player's point of view. Anything that is not one of the recognised events is {@code null}.
 *
 * <p>Attribution is vocabulary-free. Hypixel rotates ~160 cosmetic death messages, but every one
 * shares a shape: the victim is the first token and the killer is named exactly once at the end,
 * either as the last token after a preposition ({@code by Self.}, {@code fighting Self.},
 * {@code escape Self.}) or as the owner of a possessive ({@code Self's Golem.}, {@code Self's
 * holiday spirit.}, {@code Self's final #12}). Only a whole token that equals the local name is
 * ever credited, so a stray word can never be mistaken for the player unless the player is
 * literally named that word AND stands in the killer position — the position rule is what keeps a
 * player called {@code Golem} from being credited for {@code Steve was fried by Alex's Golem.}
 *
 * <p>Player-typed chat is excluded structurally: every player line carries {@code Name:} before
 * its text and none of the system lines here contain a colon, except the {@code Winners:} roll-call
 * which is matched by its anchored shape.
 *
 * <p>"The local player" is the account name or, while the player is nicked on Hypixel, the nick:
 * Hypixel prints the nick in every game line, so either name in the position rules above is
 * credited.
 *
 * <p>Shapes come from upstream sources, not from observation here: AxolotlClient's
 * {@code BedwarsMessages} (death / bed / game-end templates) and the {@code 1mshy/bedwars} and
 * {@code crow-1.8.9} mods (outcome tokens). The end-of-game winner row
 * ({@code "     Blue - FakeSlime, [VIP] Studying"}) follows a 2026 log capture and another client's
 * winner-row patterns. The outcome TITLE ({@link #parseTitle}) is the primary win/loss signal; the
 * chat outcome shapes are the fallback.
 */
public final class SessionChatLine {

    public enum Kind {
        /** Local player killed someone (not a final). */
        KILL,
        /** Local player final-killed someone. */
        FINAL_KILL,
        /** Local player died (not a final). */
        DEATH,
        /** Local player was final-killed. */
        FINAL_DEATH,
        /** Local player broke a bed. */
        BED_BREAK,
        /** The local player's team lost its bed ("BED DESTRUCTION > Your Bed …"). */
        BED_LOST,
        /** Local player's team won. */
        WIN,
        /** Local player's team lost: the game is over. */
        LOSS,
        /** Local player was eliminated mid-game ("You have been eliminated!"); the game goes on. */
        ELIMINATED,
        /** The end-of-game "1st Killer" summary row. */
        GAME_END
    }

    private static final String NAME = "[A-Za-z0-9_]{3,16}";

    /**
     * Victim first (optionally possessive: "Steve's heart was pierced by …"), then a body that
     * normally ends in "." or in the "final #n" cosmetic — the terminator is optional because one
     * sourced template ("was shot into limbo by {player}") carries none — then optional FINAL KILL!.
     */
    private static final Pattern DEATH_LINE =
            Pattern.compile("^(" + NAME + ")(?:'s)? (.+?)(?:\\.|#[0-9,]+\\.?)?( FINAL KILL!)?$");
    private static final Pattern PREPOSITION =
            Pattern.compile("(?:^|\\s)(?:by|to|with|for|of|from|against|fighting|escape|meet|seeing) (" + NAME + ")$");
    private static final Pattern POSSESSIVE = Pattern.compile("(?:^|\\s)(" + NAME + ")'s(?:\\s|$)");
    private static final Pattern SELF_DEATH_NO_KILLER = Pattern.compile(
            "^(?:fell into the void|died|hit the ground too hard|burned to death|drowned|was blown up"
                    + "|was struck by lightning|withered away|was pricked to death)$");
    private static final Pattern BED = Pattern.compile("^BED DESTRUCTION > ([A-Za-z]+) Bed (.+)$");
    /**
     * Bed Wars lobby stats hologram row (armour-stand name, colour codes already stripped). Grouped
     * thousands or at most nine plain digits, so a match always fits an int.
     */
    private static final Pattern WINSTREAK_HOLOGRAM =
            Pattern.compile("^Current Winstreak: ([0-9]{1,3}(?:,[0-9]{3})*|[0-9]{1,9})$");
    private static final Pattern WINNERS = Pattern.compile("^Winners?(?: -|:) (.+)$");
    /** Optional rank tag in front of a name in the winner row, e.g. {@code [MVP++] }. */
    private static final String RANK = "(?:\\[[^\\]\\s]+\\] )?";
    /**
     * The end-of-game winner row: the winning team's colour, then its players, each optionally
     * ranked, comma separated. The strict name list keeps it off every other {@code " - "} row.
     */
    private static final Pattern WINNER_ROW = Pattern.compile(
            "^(?:Red|Blue|Green|Yellow|Aqua|White|Pink|Gray|Grey) - (" + RANK + NAME
                    + "(?:,\\s*" + RANK + NAME + ")*)$");
    private static final Pattern RANK_PREFIX = Pattern.compile("^\\[[^\\]\\s]+\\] ");
    private static final Pattern NICKED_AS = Pattern.compile("^You are now nicked as (" + NAME + ")!$");
    /** AxolotlClient BedwarsMessages.GAME_END, leading whitespace tolerated. */
    private static final Pattern GAME_END =
            Pattern.compile("^\\s*1st Killer - ?\\[?\\w*\\+*]? \\w+ - \\d+(?: Kills?)?$");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^A-Za-z0-9_]+");

    private SessionChatLine() {
    }

    /**
     * Classify a colour-stripped chat line. {@code self} is the local player's name; a null or empty
     * self disables attribution (only WIN/LOSS/GAME_END can then match).
     */
    public static Kind parse(String plain, String self) {
        return parse(plain, self, null);
    }

    /**
     * {@link #parse(String, String)} for a player who may be nicked: {@code nick} is the name Hypixel
     * currently shows for them (null or empty when not nicked), and a line naming either name in an
     * attributed position is theirs.
     */
    public static Kind parse(String plain, String self, String nick) {
        if (plain == null) return null;
        String line = plain.trim();
        if (line.isEmpty()) return null;
        if (self != null && self.isEmpty()) self = null;
        if (nick != null && nick.isEmpty()) nick = null;
        boolean known = self != null || nick != null;

        // Colon-free system lines first; the only colon-bearing system shape is the winners roll-call.
        if (line.equals("VICTORY!") || line.equals("You won!")) return Kind.WIN;
        if (line.equals("GAME OVER!")) return Kind.LOSS;
        if (line.equals("You have been eliminated!")) return Kind.ELIMINATED;
        if (GAME_END.matcher(line).matches()) return Kind.GAME_END;
        Matcher w = WINNERS.matcher(line);
        if (w.matches()) return hasToken(w.group(1), self) || hasToken(w.group(1), nick) ? Kind.WIN : null;
        Matcher row = WINNER_ROW.matcher(line);
        if (row.matches()) {
            // Every player sees the winning team's row: naming us is a win, naming only others a loss.
            if (!known) return null;
            return namesSelf(row.group(1), self, nick) ? Kind.WIN : Kind.LOSS;
        }
        if (line.indexOf(':') >= 0) return null; // player-typed

        Matcher b = BED.matcher(line);
        if (b.matches()) {
            // Hypixel names the victim team by colour for everyone else and as "Your" for that team
            // itself (Open-Meowtils BedTracker.java:110, Raven-Scripts session.java:304), so the local
            // team's loss needs no team lookup and no self name.
            if (b.group(1).equalsIgnoreCase("Your")) return Kind.BED_LOST;
            if (!known) return null;
            // Same killer-position rule as death lines: "… by Self!", "… by Self's holiday spirit!",
            // "… after seeing Self!". Never an incidental word elsewhere in the cosmetic.
            String rest = b.group(2).trim();
            if (rest.endsWith("!")) rest = rest.substring(0, rest.length() - 1).trim();
            String breaker = killerOf(rest);
            return isSelf(breaker, self, nick) ? Kind.BED_BREAK : null;
        }

        if (!known) return null;

        Matcher d = DEATH_LINE.matcher(line);
        if (!d.matches()) return null;
        String victim = d.group(1);
        String tail = d.group(2).trim();
        boolean fin = d.group(3) != null;
        boolean victimIsSelf = isSelf(victim, self, nick);
        String killer = killerOf(tail);
        boolean killerIsSelf = isSelf(killer, self, nick);

        if (killerIsSelf && !victimIsSelf) return fin ? Kind.FINAL_KILL : Kind.KILL;
        if (victimIsSelf) {
            if (fin) return Kind.FINAL_DEATH;
            if (killer != null || SELF_DEATH_NO_KILLER.matcher(tail).matches()) return Kind.DEATH;
        }
        return null;
    }

    /**
     * The victim of a NON-final death line, whoever died: the first token when the line has the death
     * shape, carries no {@code FINAL KILL!}, and its tail either names a killer or is one of the
     * no-killer deaths ({@code fell into the void.}). Null for player-typed lines ({@code :}), for
     * {@code >} system lines (BED DESTRUCTION, TEAM ELIMINATED, channel prefixes), for final kills
     * and for everything else ({@code disconnected.}, {@code purchased Iron Forge}).
     */
    public static String deathVictim(String plain) {
        if (plain == null) return null;
        String line = plain.trim();
        if (line.isEmpty() || line.indexOf(':') >= 0 || line.indexOf('>') >= 0) return null;
        Matcher d = DEATH_LINE.matcher(line);
        if (!d.matches() || d.group(3) != null) return null;
        String tail = d.group(2).trim();
        if (killerOf(tail) != null || SELF_DEATH_NO_KILLER.matcher(tail).matches()) return d.group(1);
        return null;
    }

    /**
     * The victim of a FINAL death line, whoever died: the first token (a possessive {@code 's} dropped, as in
     * {@code Mate's heart was pierced by Foe. FINAL KILL!}) when the line has the death shape {@link #deathVictim}
     * uses and ends in {@code FINAL KILL!}. Unlike {@link #deathVictim} the tail need not name a killer: a final
     * only ever cancels, and {@link GameChatLine}'s final shape never required one either. Null for player-typed
     * lines ({@code :}), {@code >} system lines and every non-final line.
     */
    public static String finalKillVictim(String plain) {
        if (plain == null) return null;
        String line = plain.trim();
        if (line.isEmpty() || line.indexOf(':') >= 0 || line.indexOf('>') >= 0) return null;
        Matcher d = DEATH_LINE.matcher(line);
        return d.matches() && d.group(3) != null ? d.group(1) : null;
    }

    /**
     * The nick a Hypixel nick line sets: the name for {@code You are now nicked as X!}, {@code ""}
     * for {@code Your nick has been reset!}, {@code null} for any other line.
     */
    public static String parseNickChange(String plain) {
        if (plain == null) return null;
        String line = plain.trim();
        Matcher m = NICKED_AS.matcher(line);
        if (m.matches()) return m.group(1);
        return line.equals("Your nick has been reset!") ? "" : null;
    }

    /**
     * {@code line} with every whole-token occurrence of the player's name replaced by {@code <self>}
     * and of the nick by {@code <nick>}, so a diagnostic log can keep a row's shape without the
     * player's own names.
     */
    public static String maskSelf(String line, String self, String nick) {
        if (line == null) return null;
        String out = maskToken(line, self, "<self>");
        return maskToken(out, nick, "<nick>");
    }

    private static String maskToken(String line, String name, String mask) {
        if (name == null || name.isEmpty()) return line;
        return Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])",
                Pattern.CASE_INSENSITIVE).matcher(line).replaceAll(Matcher.quoteReplacement(mask));
    }

    /**
     * The {@code TEAM ELIMINATED} colour word for a scoreboard colour code ({@code 'c'} is
     * {@code Red}), the same table as {@code LobbySnapshot.teamName}; null for any other code.
     */
    public static String teamForColourCode(char code) {
        switch (Character.toLowerCase(code)) {
            case 'c': return "Red";
            case '9': return "Blue";
            case 'a': return "Green";
            case 'e': return "Yellow";
            case 'b': return "Aqua";
            case 'f': return "White";
            case 'd': return "Pink";
            case '8':
            case '7': return "Gray";
            default:  return null;
        }
    }

    /** Map a colour-stripped title to an outcome: gold VICTORY! to winners, red GAME OVER! to the rest. */
    public static Kind parseTitle(String plainTitle) {
        if (plainTitle == null) return null;
        String t = plainTitle.trim();
        if (t.equals("VICTORY!")) return Kind.WIN;
        if (t.equals("GAME OVER!")) return Kind.LOSS;
        return null;
    }

    /**
     * The player's current winstreak as shown on the Bed Wars lobby "Bed Wars Profile" hologram
     * ({@code Current Winstreak: 1,204}; Raven-Scripts session.java:104-112, HypixelRecreation
     * NPCStats.java:49). {@code -1} for any other text, and never an exception: the tick handler
     * feeds it every armour-stand name it sees.
     */
    public static int parseWinstreakHologram(String plain) {
        if (plain == null) return -1;
        Matcher m = WINSTREAK_HOLOGRAM.matcher(plain.trim());
        if (!m.matches()) return -1;
        try {
            return Integer.parseInt(m.group(1).replace(",", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * The one token a death-line tail can name as the killer: the last token when it follows a
     * preposition, or the owner of a possessive. Null when the shape names nobody in that position.
     */
    static String killerOf(String tail) {
        Matcher p = PREPOSITION.matcher(tail);
        if (p.find()) return p.group(1);
        Matcher o = POSSESSIVE.matcher(tail);
        if (o.find()) return o.group(1);
        return null;
    }

    /** Whether {@code name} is the player's account name or nick (case-insensitive, whole name). */
    static boolean isSelf(String name, String self, String nick) {
        if (name == null) return false;
        return (self != null && name.equalsIgnoreCase(self)) || (nick != null && name.equalsIgnoreCase(nick));
    }

    /** Whether a winner-row name list ({@code "Alex, [VIP] Self"}) names the player. */
    static boolean namesSelf(String names, String self, String nick) {
        for (String part : names.split(",")) {
            String name = RANK_PREFIX.matcher(part.trim()).replaceFirst("");
            if (isSelf(name, self, nick)) return true;
        }
        return false;
    }

    /** Whole-token, case-insensitive membership; never a prefix or substring match. */
    static boolean hasToken(String text, String self) {
        if (text == null || self == null || self.isEmpty()) return false;
        String want = self.toLowerCase(Locale.ROOT);
        for (String tok : TOKEN_SPLIT.split(text)) {
            if (!tok.isEmpty() && tok.toLowerCase(Locale.ROOT).equals(want)) return true;
        }
        return false;
    }
}
