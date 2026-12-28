package com.bedwarsqol.feature;

/**
 * One arcade combo number ("3x") flying off a hit player: how big, how high, what colour and where its sparks are at
 * any age. Each step of a combo is bigger, hotter and throws more sparks; from {@link #RAINBOW} on the colour runs
 * through the rainbow, and from {@link #RING} on a ring bursts out too. No state but its birth and no Minecraft types.
 * Lengths of sparks are in font pixels, x right and y down from the number's middle.
 */
public final class ComboPop {

    public static final int LIFE_MS = 1300;
    static final int RING = 5;
    static final int RAINBOW = 6;
    /** Rectangles {@link #sparks} can fill at most. */
    public static final int MAX_SPARKS = 32 + 24;

    /** It leaves by shrinking, not fading: its outline is drawn over itself and would turn muddy. */
    private static final int LEAVE_MS = 1100;
    private static final int SPARK_MS = 600, RING_MS = 350, RING_SPARKS = 24;
    private static final int[] HEAT = {0xFFFFFF, 0xFFFF55, 0xFFAA00, 0xFF5555, 0xFF55FF};

    public final int level;
    public final long bornMs;
    /** 1 flies right, -1 left: steps take turns, so the numbers do not cover each other or the player. */
    public final int side;

    public ComboPop(int level, long bornMs, int side) {
        this.level = Math.max(1, level);
        this.bornMs = bornMs;
        this.side = side < 0 ? -1 : 1;
    }

    public String text() {
        return level + "x";
    }

    public boolean alive(long nowMs) {
        long age = nowMs - bornMs;
        return age >= 0 && age < LIFE_MS;
    }

    /** The size it settles at against a first step's: bigger with every step. */
    public float size() {
        return 1f + 0.13f * Math.min(level - 1, 8);
    }

    /** Its size now: it slams in from twice {@link #size}, dips, settles, and shrinks away at the end. */
    public float scale(long nowMs) {
        float age = nowMs - bornMs;
        if (age < 90f) return size() * (2.1f - 1.25f * (age / 90f));
        if (age < 170f) return size() * (0.85f + 0.15f * ((age - 90f) / 80f));
        if (age < LEAVE_MS) return size();
        float left = Math.max(0f, (LIFE_MS - age) / (LIFE_MS - LEAVE_MS));
        return size() * left * (2f - left);
    }

    /** Blocks travelled to its side and up: fast off the player, then hanging. */
    public float drift(long nowMs) {
        float t = Math.min(1f, Math.max(0f, (nowMs - bornMs) / (float) LIFE_MS));
        float left = 1f - t;
        return 1f - left * left * left;
    }

    /** Its colour now, no alpha: white, yellow, orange, red, pink, then a running rainbow. */
    public int rgb(long nowMs) {
        if (level < RAINBOW) return HEAT[level - 1];
        return hue(((nowMs - bornMs) % 500L) / 500f);
    }

    /**
     * The sparks now: squares into {@code xy} (left, top, right, bottom each) and {@code argb}, both with room for
     * {@link #MAX_SPARKS}. Returns how many.
     */
    public int sparks(long nowMs, float[] xy, int[] argb) {
        float age = nowMs - bornMs;
        int n = 0;
        if (age >= 0f && age < SPARK_MS) {
            int count = Math.min(32, 6 + 4 * level);
            float s = age / 1000f, fade = 1f - age / SPARK_MS;
            for (int i = 0; i < count; i++) {
                double angle = (i + random(i, 1)) / count * 2.0 * Math.PI;
                float speed = 45f + 75f * random(i, 2);
                float x = (float) Math.cos(angle) * speed * s;
                float y = (float) Math.sin(angle) * speed * s - 25f * s + 110f * s * s; // thrown up a little, then falls
                n = square(xy, argb, n, x, y, 0.6f + 1.4f * fade, fade, i % 3 == 0 ? 0xFFFFFF : rgb(nowMs));
            }
        }
        if (level >= RING && age >= 0f && age < RING_MS) {
            float t = age / RING_MS, reach = 8f + 26f * (1f - (1f - t) * (1f - t));
            for (int i = 0; i < RING_SPARKS; i++) {
                double angle = i / (double) RING_SPARKS * 2.0 * Math.PI;
                n = square(xy, argb, n, (float) Math.cos(angle) * reach, (float) Math.sin(angle) * reach, 1.6f, 1f - t,
                        rgb(nowMs));
            }
        }
        return n;
    }

    private static int square(float[] xy, int[] argb, int n, float x, float y, float size, float alpha, int rgb) {
        xy[4 * n] = x - size / 2f;
        xy[4 * n + 1] = y - size / 2f;
        xy[4 * n + 2] = x + size / 2f;
        xy[4 * n + 3] = y + size / 2f;
        argb[n] = Math.round(255f * alpha) << 24 | rgb;
        return n + 1;
    }

    /** 0 to 1, the same for a spark all its life. */
    private float random(int spark, int salt) {
        long h = (bornMs * 31L + spark) * 0x9E3779B97F4A7C15L + salt * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 32;
        h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 32;
        return (h & 0xFFFFFF) / (float) 0x1000000;
    }

    /** A bright, slightly soft colour of the rainbow, 0 to 1 around it. */
    private static int hue(float h) {
        float r = Math.abs(h * 6f - 3f) - 1f, g = 2f - Math.abs(h * 6f - 2f), b = 2f - Math.abs(h * 6f - 4f);
        return channel(r) << 16 | channel(g) << 8 | channel(b);
    }

    private static int channel(float v) {
        return 85 + Math.round(170f * Math.max(0f, Math.min(1f, v)));
    }
}
