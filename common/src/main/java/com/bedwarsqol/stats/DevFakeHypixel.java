package com.bedwarsqol.stats;

/**
 * The dev-only fake-Hypixel switch: {@code -Dcobblify.dev.fakeHypixel=split}, which cobdev stages for its dev
 * runtimes so the Split smoke can run in a singleplayer world. It only ever lets the one named feature's own Hypixel
 * host check pass; stats lookups, Urchin, the chat relay and every other caller of the real host check never see it.
 */
public final class DevFakeHypixel {

    /** The system property cobdev stages for dev runtimes. */
    public static final String PROPERTY = "cobblify.dev.fakeHypixel";
    /** Split, the only feature the switch can name. */
    public static final String SPLIT = "split";

    private DevFakeHypixel() {
    }

    /**
     * Whether {@code feature}'s Hypixel host check passes because of the switch: only in the dev environment
     * ({@code FabricLoader.isDevelopmentEnvironment()}, false in every release install), only in singleplayer, only
     * for {@link #SPLIT}, and only when the property is exactly {@code split} (surrounding blanks ignored).
     */
    public static boolean allows(String feature, boolean devEnvironment, boolean singleplayer, String propertyValue) {
        if (!devEnvironment || !singleplayer || propertyValue == null) return false;
        return SPLIT.equals(feature) && SPLIT.equals(propertyValue.trim());
    }
}
