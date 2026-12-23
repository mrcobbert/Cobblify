package com.bedwarsqol.spotify;

import com.bedwarsqol.feature.chat.ChatLines;

import java.text.Normalizer;

/**
 * A title or an artist as the card draws it (TASK A18). It comes from outside, so it is cleaned once, on entry: no
 * formatting codes, control, bidi, zero-width or surrogate characters ({@link ChatLines#plain}), at most two accents
 * on a letter, at most {@value #MAX} characters.
 */
public final class SongText {

    static final int MAX = 64;
    private static final int MARKS = 2;

    private SongText() {}

    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String s = ChatLines.plain(Normalizer.normalize(raw, Normalizer.Form.NFC));
        StringBuilder out = new StringBuilder();
        int marks = MARKS; // an accent needs a letter before it
        for (int i = 0; i < s.length() && out.length() < MAX; i++) {
            char c = s.charAt(i);
            int type = Character.getType(c);
            boolean mark = type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                    || type == Character.COMBINING_SPACING_MARK;
            marks = mark ? marks + 1 : 0;
            if (marks <= MARKS) {
                out.append(c);
            }
        }
        return out.toString().trim();
    }
}
