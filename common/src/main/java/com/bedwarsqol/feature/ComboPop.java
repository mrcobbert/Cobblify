package com.bedwarsqol.feature;

/**
 * One combo number ("3x") beside a hit player, drawn flat from its own pixel digits: where it is, how big, and which
 * coloured squares it is made of at any age. It pops in at full strength, holds still to be read, and shrinks away; the
 * next step sends it off at once, so there is only ever one number to read. Each step is bigger, warmer and throws a
 * few more sparks. A hit that was a W tap has a W key beside its number, pressed once. No Minecraft types. Lengths are in pixels of the digits, x right and y down from the number's middle.
 */
public final class ComboPop {

    public static final int LIFE_MS = 950;
    /** Squares {@link #squares} can fill at most: three digits and an x with their edges, the sparks and the key. */
    public static final int MOST = 850;

    /** How it stands to the hit player, in blocks: the gap from their middle to its near edge, and its height above their feet. */
    public static final float GAP = 0.86f, HEIGHT = 1.8f;
    /** Always this side (-1 is left, away from the sword), so the eye never has to look for it. */
    public static final int SIDE = -1;
    public static final float TILT = -5f;

    private static final int LEAVE_MS = 140, REPLACED_MS = 60;
    private static final int X_LATER_MS = 30, FLASH_MS = 90;
    private static final int SHINE_FROM_MS = 190, SHINE_MS = 230, SHINE_STEP = 3;
    private static final int SPARK_MS = 280;
    private static final int RISE_MS = 420, FORWARD_MS = 700;

    private static final int EDGE = 0x141829, FLASH = 0xFFFBF0;
    /** Top, bottom and underside of the letters for each step: white, yellow, orange, red, pink, then yellow into pink. */
    private static final int[][] COLOURS = {
            {0xFFFFFF, 0xDCE4F4, 0x8492B4}, {0xFFF7B0, 0xFFCB2E, 0xBF7A10}, {0xFFDC7C, 0xFF8E1C, 0xB4470C},
            {0xFFAA84, 0xF03C3C, 0x941A32}, {0xFFA6D8, 0xEE3496, 0x8C155A}, {0xFFF29A, 0xFF3585, 0x861248}};

    private static final int ROWS = 10;
    private static final String[][] DIGITS = {
            {".#####.", "#######", "##...##", "##...##", "##...##", "##...##", "##...##", "##...##", "#######", ".#####."},
            {"..##..", ".###..", "####..", "..##..", "..##..", "..##..", "..##..", "..##..", "######", "######"},
            {".#####.", "#######", "##...##", ".....##", "...####", ".#####.", "####...", "##.....", "#######", "#######"},
            {".#####.", "#######", "##...##", ".....##", "..####.", "..####.", ".....##", "##...##", "#######", ".#####."},
            {"....###", "...####", "..##.##", ".##..##", "##...##", "#######", "#######", ".....##", ".....##", ".....##"},
            {"#######", "#######", "##.....", "######.", "#######", ".....##", ".....##", "##...##", "#######", ".#####."},
            {".#####.", "#######", "##.....", "##.....", "######.", "#######", "##...##", "##...##", "#######", ".#####."},
            {"#######", "#######", ".....##", "....##.", "....##.", "...##..", "...##..", "..##...", "..##...", "..##..."},
            {".#####.", "#######", "##...##", "##...##", ".#####.", ".#####.", "##...##", "##...##", "#######", ".#####."},
            {".#####.", "#######", "##...##", "##...##", "#######", ".######", ".....##", ".....##", "#######", ".#####."}};
    /** The W key: when it comes, when it is down (since it came), its size against the digits', and its letter. */
    private static final int KEY_LATER_MS = 40, KEY_DOWN_MS = 90, KEY_UP_MS = 230;
    private static final float KEY_SCALE = 0.9f, KEY_GAP = 1.6f;
    /** Pixels of its face each way; one more row below is its side, which goes when it is down. */
    private static final int KEY = 9;
    private static final int KEY_TOP = 0xFFFFFF, KEY_FACE = 0xE6E6E6, KEY_PRESSED = 0xC0DCFF, KEY_SIDE = 0x7C869E;
    private static final String[] W = {"#...#", "#.#.#", "#.#.#", "#.#.#", ".#.#."};
    private static final String[] X = {"......", "......", "......", "......", "##..##", ".####.", "..##..", "..##..", ".####.", "##..##"};

    public final int step;
    public final long bornMs;
    private final boolean wTap;
    private final String[][] glyphs;
    private final int width;
    private long leavesMs;
    private int leaveMs = LEAVE_MS;

    public ComboPop(int step, long bornMs, boolean wTap) {
        this.step = Math.max(1, step);
        this.bornMs = bornMs;
        this.wTap = wTap;
        this.leavesMs = bornMs + LIFE_MS - LEAVE_MS;
        String digits = String.valueOf(Math.min(999, this.step));
        glyphs = new String[digits.length() + 1][];
        int w = 0;
        for (int i = 0; i < glyphs.length; i++) {
            glyphs[i] = i < digits.length() ? DIGITS[digits.charAt(i) - '0'] : X;
            w += glyphs[i][0].length() + (i == 0 ? 0 : 1);
        }
        width = w;
    }

    /** The next step landed: it leaves at once. */
    public void replaced(long nowMs) {
        if (nowMs >= leavesMs) return;
        leavesMs = nowMs;
        leaveMs = REPLACED_MS;
    }

    public boolean alive(long nowMs) {
        return nowMs >= bornMs && nowMs < leavesMs + leaveMs;
    }

    /** Its size against a first step's. */
    public float size() {
        return 1f + 0.08f * Math.min(step - 1, 7);
    }

    /** Pixels from its middle to its side, edge included, at {@link #size}. */
    public float halfWidth() {
        return (width / 2f + 1f) * size();
    }

    /** Blocks it has gone the way the hit threw the player: about as fast as they fly, so you do not run past it. */
    public float forward(long nowMs) {
        return 2f * easeOut((nowMs - bornMs) / (float) FORWARD_MS);
    }

    /** Blocks it has risen. */
    public float up(long nowMs) {
        return 0.28f * easeOut((nowMs - bornMs) / (float) RISE_MS);
    }

    /**
     * Everything to draw now, back to front: squares into {@code xy} (left, top, right, bottom each) and {@code argb},
     * both with room for {@link #MOST}. Returns how many.
     */
    public int squares(long nowMs, float[] xy, int[] argb) {
        if (!alive(nowMs)) return 0;
        float age = nowMs - bornMs;
        int n = sparks(age, xy, argb);
        float left = nowMs < leavesMs ? 1f : 1f - (nowMs - leavesMs) / (float) leaveMs;
        float leaving = left * (2f - left);
        for (int layer = 0; layer < 3; layer++) { // the edges of all glyphs lie under the faces of all glyphs
            float x = -width / 2f;
            for (int i = 0; i < glyphs.length; i++) {
                float own = age - (i == glyphs.length - 1 ? X_LATER_MS : 0);
                if (own >= 0f) n = glyph(layer, glyphs[i], x, pop(own), leaving * size(), own, xy, argb, n);
                x += glyphs[i][0].length() + 1;
            }
        }
        return wTap && age >= KEY_LATER_MS ? key(age - KEY_LATER_MS, leaving, xy, argb, n) : n;
    }

    /** The W key on the number's far side, so the number stays where it is without one. */
    private int key(float age, float leaving, float[] xy, int[] argb, int n) {
        float scale = KEY_SCALE * size() * pop(age) * leaving;
        float x = SIDE * (halfWidth() + (KEY_GAP + KEY_SCALE * KEY / 2f) * size()) * leaving, y = size() * leaving;
        int top = age >= KEY_DOWN_MS && age < KEY_UP_MS ? 1 : 0, letter = (KEY - W.length) / 2;
        for (int r = top - 1; r <= KEY + 1; r++) {
            for (int c = -1; c <= KEY; c++) {
                boolean side = c < 0 || c == KEY, end = r < top || r > KEY;
                if (side && end) continue; // the corners are left off
                int rgb = side || end ? EDGE : r == KEY ? KEY_SIDE : on(W, r - top - letter, c - letter) ? EDGE
                        : r == top ? KEY_TOP : top == 1 ? KEY_PRESSED : KEY_FACE;
                float px = x + (c - KEY / 2f) * scale, py = y + (r - (KEY + 1) / 2f) * scale;
                n = put(xy, argb, n, px, py, px + scale, py + scale, 0xFF000000 | rgb);
            }
        }
        return n;
    }

    /** Lands large, dips a little under its size and is still after a fifth of a second. */
    static float pop(float age) {
        return 1f + 0.36f * (float) (Math.exp(-age / 55f) * Math.cos(age / 35f));
    }

    /** One glyph around its own middle: its dark edge, then its underside, then its face. */
    private int glyph(int layer, String[] g, float x, float pop, float size, float age, float[] xy, int[] argb, int n) {
        int[] colours = COLOURS[Math.min(step, COLOURS.length) - 1];
        int cols = g[0].length();
        float scale = pop * size, at = (x + cols / 2f) * size * (0.65f + 0.35f * pop); // glyphs move apart a little as they pop
        float flash = Math.max(0f, 1f - age / FLASH_MS);
        float shine = step < SHINE_STEP ? -99f : -3f + (age - SHINE_FROM_MS) / SHINE_MS * (width + ROWS);
        for (int r = -1; r <= ROWS + 1; r++) {
            for (int c = -1; c <= cols; c++) {
                int rgb;
                if (layer == 0) {
                    if (!edge(g, r, c)) continue;
                    rgb = EDGE;
                } else if (layer == 1) {
                    if (!underside(g, r, c)) continue;
                    rgb = mix(colours[2], FLASH, flash);
                } else {
                    if (!on(g, r, c)) continue;
                    rgb = mix(colours[0], colours[1], r / (ROWS - 1f));
                    if (!on(g, r - 1, c)) rgb = mix(rgb, 0xFFFFFF, 0.45f);
                    float across = x + width / 2f + c + r * 0.6f - shine;
                    if (across >= 0f && across < 2.5f) rgb = mix(rgb, 0xFFFFFF, 0.6f);
                    rgb = mix(rgb, FLASH, flash);
                }
                float px = at + (c - cols / 2f) * scale, py = (r - ROWS / 2f) * scale;
                n = put(xy, argb, n, px, py, px + scale, py + scale, 0xFF000000 | rgb);
            }
        }
        return n;
    }

    /** Single pixels that jump off the number's outline, none towards the player. */
    private int sparks(float age, float[] xy, int[] argb) {
        if (age >= SPARK_MS) return 0;
        int n = 0, rays = 7 + 2 * Math.min(step, 5);
        int[] colours = COLOURS[Math.min(step, COLOURS.length) - 1];
        float t = age / SPARK_MS, small = 1f - t * t;
        float rx = halfWidth() + 1f, ry = (ROWS / 2f + 1f) * size() + 1f, reach = (3f + 0.9f * Math.min(step, 8)) * easeOut(t);
        for (int i = 0; i < rays; i++) {
            // 260 degrees, open towards the player
            double angle = Math.toRadians((SIDE < 0 ? 50 : 230) + 260.0 * (i + 0.5) / rays);
            float dx = (float) Math.cos(angle), dy = (float) Math.sin(angle), far = i % 2 == 0 ? 1f : 0.55f;
            float half = (i % 2 == 0 ? 0.8f : 0.55f) * small * size(), x = dx * (rx + reach * far), y = dy * (ry + reach * far);
            n = put(xy, argb, n, x - half, y - half, x + half, y + half, 0xFF000000 | (i % 2 == 0 ? colours[0] : colours[1]));
        }
        return n;
    }

    private static boolean on(String[] g, int r, int c) {
        return r >= 0 && r < g.length && c >= 0 && c < g[r].length() && g[r].charAt(c) == '#';
    }

    /** Under the lowest pixel of a column only: inside a 3 or a 9 it would close the gaps that make them readable. */
    private static boolean underside(String[] g, int r, int c) {
        if (!on(g, r - 1, c)) return false;
        for (int below = r; below < ROWS; below++) if (on(g, below, c)) return false;
        return true;
    }

    /** The letters and their underside with one pixel round them, corners left off. */
    private static boolean edge(String[] g, int r, int c) {
        return body(g, r, c) || body(g, r - 1, c) || body(g, r + 1, c) || body(g, r, c - 1) || body(g, r, c + 1);
    }

    private static boolean body(String[] g, int r, int c) {
        return on(g, r, c) || on(g, r - 1, c);
    }

    private static int put(float[] xy, int[] argb, int n, float x0, float y0, float x1, float y1, int colour) {
        xy[4 * n] = x0;
        xy[4 * n + 1] = y0;
        xy[4 * n + 2] = x1;
        xy[4 * n + 3] = y1;
        argb[n] = colour;
        return n + 1;
    }

    private static float easeOut(float t) {
        float left = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - left * left * left;
    }

    private static int mix(int a, int b, float t) {
        int r = Math.round((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t);
        int g = Math.round((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t);
        return r << 16 | g << 8 | Math.round((a & 255) + ((b & 255) - (a & 255)) * t);
    }
}
