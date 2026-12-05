package com.bedwarsqol.feature;

/**
 * The Split module's home-forge learner: the home forge is the first iron/gold item the player sees within
 * {@link #LEARN_RANGE} blocks while able to learn (alive, in a game). {@link SplitEngine} wraps one and makes every
 * other Split decision. Positions are passed in, so this holds no Minecraft state.
 */
public final class SplitRules {

    public static final double LEARN_RANGE = 16.0;

    private boolean locked;
    private double forgeX, forgeY, forgeZ;

    /** Forgets the forge. */
    public void reset() {
        locked = false;
        forgeX = forgeY = forgeZ = 0;
    }

    /**
     * Offer one iron/gold item position. Locks the forge on the first in-range offer when
     * {@code canLearn}; ignored once locked. Returns whether it locked now.
     */
    public boolean offerResource(boolean canLearn, double px, double py, double pz, double ix, double iy, double iz) {
        if (locked || !canLearn) return false;
        double dx = ix - px, dy = iy - py, dz = iz - pz;
        if (dx * dx + dy * dy + dz * dz > LEARN_RANGE * LEARN_RANGE) return false;
        forgeX = ix;
        forgeY = iy;
        forgeZ = iz;
        locked = true;
        return true;
    }

    public boolean hasForge() {
        return locked;
    }

    public double forgeX() {
        return forgeX;
    }

    public double forgeY() {
        return forgeY;
    }

    public double forgeZ() {
        return forgeZ;
    }

    /** First {@code §[0-9a-f]} colour code (lower-case) in a formatted string, or 0. */
    public static char leadingColour(String formatted) {
        if (formatted == null) return 0;
        for (int i = 0; i + 1 < formatted.length(); i++) {
            if (formatted.charAt(i) != '§') continue;
            char c = Character.toLowerCase(formatted.charAt(i + 1));
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) return c;
        }
        return 0;
    }
}
