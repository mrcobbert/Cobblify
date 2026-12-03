package com.bedwarsqol.feature;

/**
 * Own Nametag, an option of the Ornithe build (Lunar has its own): the player's own name tag above their head in
 * third person. Vanilla never draws it; this only decides when it may, and vanilla then draws it like any other
 * player's tag (team prefix and suffix, the below-name score, dimmed while sneaking).
 */
public final class NametagRules {

    public static final boolean DEFAULT_OWN_NAMETAG = true;

    private NametagRules() {
    }

    /**
     * Whether the player's own tag is drawn this frame. It follows what vanilla does for other players: hidden
     * with the HUD (F1), while invisible and while something rides the player. {@code guiPreview} is the player
     * model a screen draws (the inventory), which never gets a tag.
     */
    public static boolean showOwn(boolean enabled, boolean thirdPerson, boolean guiEnabled, boolean invisible,
                                  boolean ridden, boolean guiPreview) {
        return enabled && thirdPerson && guiEnabled && !invisible && !ridden && !guiPreview;
    }
}
