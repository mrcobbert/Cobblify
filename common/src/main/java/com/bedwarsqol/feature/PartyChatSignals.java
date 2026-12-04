package com.bedwarsqol.feature;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Hypixel's English party system lines that mean the party's membership or roles changed. A match
 * only asks for a fresh {@code hypixel:party_info} reply, so a faked line costs at most one request.
 *
 * <p>Every pattern is anchored at both ends on the colour-stripped, lower-cased line, after leading
 * {@code [...]} groups are dropped (a rank, or our own ChatNameTags bracket). Party chat
 * ({@code Party > ...}) and chat lines with a {@code name:} head never match: a name token cannot hold
 * {@code :} or a space, so such a head fails at position 0.
 */
public final class PartyChatSignals {

    private static final String NAME = "[a-z0-9_]{1,16}";
    /** A name with optional rank brackets in front, for names in the middle of a line. */
    private static final String RANKED = "(?:\\[[^\\]]*\\] )*" + NAME;

    private static final Pattern[] LINES = {
            // You joined / someone joined / the party you queued into.
            Pattern.compile("^you have joined " + RANKED + "'s? party!$"),
            Pattern.compile("^" + NAME + " (?:has )?joined the party[.!]?$"),
            Pattern.compile("^you'll be partying with: .+$"),
            // Someone left or was removed; we were kicked or left.
            Pattern.compile("^" + NAME + " (?:has )?left the party\\.?$"),
            Pattern.compile("^" + NAME + " has been removed from the party\\.?$"),
            Pattern.compile("^kicked " + RANKED + " because they were offline\\.?$"),
            Pattern.compile("^" + NAME + " was removed from your party because they disconnected\\.?$"),
            Pattern.compile("^you (?:have been|were) kicked from the party(?: by " + RANKED + ")?\\.?$"),
            Pattern.compile("^you left the party\\.?$"),
            // Disbanded.
            Pattern.compile("^the party was disbanded(?: because [^:]+)?\\.?$"),
            Pattern.compile("^" + NAME + " has disbanded the party!?$"),
            // Leadership and roles.
            Pattern.compile("^the party was transferred to " + RANKED
                    + "(?: by " + RANKED + "| because " + RANKED + " left)?\\.?$"),
            Pattern.compile("^" + NAME + " has promoted " + RANKED + " to party (?:leader|moderator)\\.?$"),
            Pattern.compile("^" + NAME + " has demoted " + RANKED + " to party member\\.?$"),
            // A rejected /pc: we are not in a party.
            Pattern.compile("^you are not (?:currently )?in a party(?: right now)?\\.?$"),
    };

    private PartyChatSignals() {
    }

    /** True for a party membership or role change line (see the class comment). */
    public static boolean isMembershipChange(String plain) {
        if (plain == null) return false;
        String msg = plain.trim();
        if (msg.isEmpty()) return false;
        String lower = stripLeadingBrackets(msg.toLowerCase(Locale.ROOT));
        if (lower.startsWith("party >")) return false;
        for (Pattern p : LINES) {
            if (p.matcher(lower).matches()) return true;
        }
        return false;
    }

    /** Drop leading {@code [...]} groups, as {@link PartyEpoch} does. */
    private static String stripLeadingBrackets(String lower) {
        int i = 0;
        while (i < lower.length() && lower.charAt(i) == '[') {
            int close = lower.indexOf(']', i);
            if (close < 0) break;
            i = close + 1;
            while (i < lower.length() && lower.charAt(i) == ' ') i++;
        }
        return i == 0 ? lower : lower.substring(i);
    }
}
