package com.bedwarsqol.config;

import com.bedwarsqol.gui.render.GuiTheme;
import com.bedwarsqol.hud.HudPlacement;
import com.bedwarsqol.stats.BackendTarget;
import com.google.gson.Gson;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Covers the {@code moduleTheme} -> {@code guiAccent} config migration and the pure token normalization
 * in {@link GuiTheme}. The migration is deliberately Gson-driven: an old JSON with {@code moduleTheme}
 * loads (unknown members are ignored), defaults {@code guiAccent} to pale-blue, and drops the legacy key on
 * the next save.
 */
public class ClientSettingsConfigTest {

    private static final Gson GSON = new Gson();

    // Legacy config: a removed moduleTheme index plus a couple of real, unrelated settings.
    private static final String LEGACY_JSON = "{\"moduleTheme\":7,\"guiSize\":1,\"autoGg\":true}";

    @Test
    public void legacyModuleThemeMigratesToTheDefaultAccentAndKeepsUnrelated() {
        ClientSettings s = GSON.fromJson(LEGACY_JSON, ClientSettings.class);
        s.sanitize();
        assertEquals("legacy moduleTheme collapses to the default accent", "pale-blue", s.guiAccent);
        assertEquals("unrelated int setting survives", 1, s.guiSize);
        assertTrue("unrelated boolean setting survives", s.autoGg);
    }

    @Test
    public void serializeWritesGuiAccentAndDropsLegacyKey() {
        ClientSettings s = GSON.fromJson(LEGACY_JSON, ClientSettings.class);
        s.sanitize();
        String out = GSON.toJson(s);
        assertTrue("guiAccent is now serialized", out.contains("guiAccent"));
        assertFalse("the legacy moduleTheme key is gone", out.contains("moduleTheme"));
    }

    // Config from a build that still had the anticheat module, the Urchin fusion toggle or Chat Heads.
    private static final String ANTICHEAT_JSON = "{\"anticheat\":true,\"acAntiKb\":false,"
            + "\"acThroughWall\":true,\"acAutoblock\":false,\"acEating\":true,\"acNoSlow\":false,"
            + "\"urchinAcFusion\":true,\"chatPlayerHeads\":true,\"guiSize\":1,\"autoGg\":true}";

    // settingsVersion v1: right-anchored HUDs shipped at X = +5 (5 GUI px off the right edge).

    private static final String V0_SHIPPED_JSON = "{\"sessionStatsHudX\":5,\"sessionStatsHudAnchor\":2,"
            + "\"diamondTimerHudX\":5,\"diamondTimerHudAnchor\":2,\"emeraldTimerHudX\":5,\"emeraldTimerHudAnchor\":2,"
            + "\"sessionStatsBackgroundEnabled\":true,\"guiSize\":1}";

    @Test
    public void shippedRightAnchoredDefaultsMigrateOnScreenOnce() {
        ClientSettings s = GSON.fromJson(V0_SHIPPED_JSON, ClientSettings.class);
        assertEquals("a pre-stamp file reads version 0", 0, s.settingsVersion);
        s.sanitize();
        assertEquals(-5, s.sessionStatsHudX);
        assertEquals(-5, s.diamondTimerHudX);
        assertEquals(-5, s.emeraldTimerHudX);
        assertEquals(ClientSettings.CURRENT_SETTINGS_VERSION, s.settingsVersion);
        assertEquals("unrelated setting survives", 1, s.guiSize);
        String out = GSON.toJson(s);
        assertTrue("the stamp is written",
                out.contains("\"settingsVersion\":" + ClientSettings.CURRENT_SETTINGS_VERSION));
        assertFalse("the removed Background key is gone", out.contains("sessionStatsBackgroundEnabled"));
    }

    @Test
    public void migrationKeepsBoxesTheUserMoved() {
        ClientSettings moved = GSON.fromJson("{\"sessionStatsHudX\":40,\"sessionStatsHudAnchor\":2}", ClientSettings.class);
        moved.sanitize();
        assertEquals(40, moved.sessionStatsHudX);

        ClientSettings otherAnchor = GSON.fromJson("{\"sessionStatsHudX\":5,\"sessionStatsHudAnchor\":0}", ClientSettings.class);
        otherAnchor.sanitize();
        assertEquals("a left-anchored +5 is a real position", 5, otherAnchor.sessionStatsHudX);

        ClientSettings stamped = GSON.fromJson("{\"settingsVersion\":1,\"sessionStatsHudX\":5,\"sessionStatsHudAnchor\":2}", ClientSettings.class);
        stamped.sanitize();
        assertEquals("an already-migrated file is never touched again", 5, stamped.sessionStatsHudX);
    }

    @Test
    public void freshDefaultsSitOnScreenAndAreStamped() {
        ClientSettings s = new ClientSettings();
        s.sanitize();
        // Settings v3: a fresh install puts every module in the default layout, which keeps them on screen.
        assertEquals(HudPlacement.AUTO, s.sessionStatsHudAnchor);
        assertEquals(HudPlacement.AUTO, s.diamondTimerHudAnchor);
        assertEquals(HudPlacement.AUTO, s.emeraldTimerHudAnchor);
        assertEquals(ClientSettings.CURRENT_SETTINGS_VERSION, s.settingsVersion);
    }

    @Test
    public void staleAnticheatKeysAreIgnoredAndDropOnSave() {
        ClientSettings s = GSON.fromJson(ANTICHEAT_JSON, ClientSettings.class);
        s.sanitize();
        assertEquals("unrelated int setting survives", 1, s.guiSize);
        assertTrue("unrelated boolean setting survives", s.autoGg);
        String out = GSON.toJson(s);
        assertFalse("anticheat key is gone", out.contains("anticheat"));
        assertFalse("per-check keys are gone", out.contains("acAntiKb"));
        assertFalse("fusion key is gone", out.contains("urchinAcFusion"));
        assertFalse("the removed Chat Heads key is gone", out.contains("chatPlayerHeads"));
    }

    /** The Players page and its hotkey were removed (0.16.3): a saved hotkey is ignored and drops on save. */
    @Test
    public void removedPlayersHotkeyDrops() {
        ClientSettings old = GSON.fromJson("{\"playersKeyCode\":25,\"settingsKeyCode\":34,\"guiSize\":1}",
                ClientSettings.class);
        old.sanitize();
        assertEquals("unrelated key survives", 34, old.settingsKeyCode);
        assertEquals("unrelated setting survives", 1, old.guiSize);
        String out = GSON.toJson(old);
        assertFalse("the removed Players key is gone", out.contains("playersKeyCode"));
    }

    // Backend resolution (backendTarget()): the test classpath carries a canary
    // cobblify-backend.properties (common/src/test/resources), so the "baked" pair is observable
    // here without a real build-time injection. See BackendDefaultsTest for the parsing rules.
    private static final String BAKED_URL = "https://baked-canary.test";
    private static final String BAKED_TOKEN = "BAKED_CANARY_TOKEN_00000000";

    @Test
    public void emptyFieldsResolveTheBakedPair() {
        ClientSettings s = new ClientSettings();
        s.sanitize();
        BackendTarget t = s.backendTarget();
        assertEquals("a config predating the change picks up the baked URL", BAKED_URL, t.url);
        assertEquals(BAKED_TOKEN, t.token);
        assertTrue(t.isConfigured());
    }

    @Test
    public void customUrlNeverPairsWithTheBakedToken() {
        ClientSettings s = new ClientSettings();
        s.statsBackendUrl = "https://my-own.example";
        BackendTarget t = s.backendTarget();
        assertEquals("https://my-own.example", t.url);
        assertEquals("no user token set -> no token at all, never the baked one", "", t.token);
        s.statsBackendToken = "user-token";
        t = s.backendTarget();
        assertEquals("https://my-own.example", t.url);
        assertEquals("user-token", t.token);
    }

    @Test
    public void clearingTheCustomUrlFallsBackToBaked() {
        ClientSettings s = new ClientSettings();
        s.statsBackendUrl = "https://my-own.example";
        s.statsBackendToken = "user-token";
        s.statsBackendUrl = ClientSettings.DEFAULT_STATS_BACKEND_URL; // what `statsurl clear` does
        BackendTarget t = s.backendTarget();
        assertEquals(BAKED_URL, t.url);
        assertEquals(BAKED_TOKEN, t.token);
    }

    @Test
    public void savedJsonNeverContainsBakedValues() {
        ClientSettings s = new ClientSettings();
        s.sanitize();
        s.backendTarget(); // resolution must not write anything into the persisted fields
        String out = GSON.toJson(s);
        assertFalse("baked URL never persisted", out.contains(BAKED_URL));
        assertFalse("baked token never persisted", out.contains(BAKED_TOKEN));
        // The persisted key set is unchanged: the user-override fields still serialize, empty.
        assertTrue(out.contains("\"statsBackendUrl\":\"\""));
        assertTrue(out.contains("\"statsBackendToken\":\"\""));
    }

    @Test
    public void normalizeTokenDefaultsAndPreserves() {
        assertEquals("pale-blue", GuiTheme.normalizeToken(null));
        assertEquals("pale-blue", GuiTheme.normalizeToken(""));
        assertEquals("orange", GuiTheme.normalizeToken("ORANGE"));
        assertEquals("blue", GuiTheme.normalizeToken("  Blue  "));
        assertEquals("pale-blue", GuiTheme.normalizeToken("chartreuse"));
        assertEquals("teal", GuiTheme.normalizeToken("Teal"));
        assertEquals("purple", GuiTheme.normalizeToken("Purple"));
        assertEquals("red", GuiTheme.normalizeToken("red"));
    }

    @Test
    public void fromTokenResolvesAccents() {
        assertEquals(GuiTheme.Accent.PALE_BLUE, GuiTheme.fromToken(null));
        assertEquals(GuiTheme.Accent.PALE_BLUE, GuiTheme.fromToken(""));
        assertEquals(GuiTheme.Accent.PALE_BLUE, GuiTheme.fromToken("chartreuse"));
        assertEquals(GuiTheme.Accent.TEAL, GuiTheme.fromToken("teal"));
        assertEquals(GuiTheme.Accent.WHITE, GuiTheme.fromToken("white"));
        assertEquals(GuiTheme.Accent.ORANGE, GuiTheme.fromToken("ORANGE"));
        assertEquals(GuiTheme.Accent.RED, GuiTheme.fromToken("RED"));
        assertEquals(GuiTheme.Accent.BLUE, GuiTheme.fromToken("blue"));
    }

    /** {@code /bw mode} persists under its original JSON key and survives a save/load; garbage sanitises to auto. */
    @Test
    public void statsModeRoundTripsAndSanitises() {
        ClientSettings s = new ClientSettings();
        s.chatStatsMode = "fours";
        s.sanitize();
        String json = GSON.toJson(s);
        assertTrue(json.contains("\"chatStatsMode\":\"fours\""));
        ClientSettings back = GSON.fromJson(json, ClientSettings.class);
        back.sanitize();
        assertEquals("fours", back.chatStatsMode);

        ClientSettings hand = GSON.fromJson("{\"chatStatsMode\":\"4s\"}", ClientSettings.class);
        hand.sanitize();
        assertEquals("auto", hand.chatStatsMode); // a typed synonym is not a stored token
        ClientSettings absent = GSON.fromJson("{}", ClientSettings.class);
        absent.sanitize();
        assertEquals("auto", absent.chatStatsMode);
    }

    /**
     * Interim code review, I2: the https-only rule guarded only {@code /cobblify statsurl}. A URL
     * saved by an older build was loaded verbatim, so an {@code http://} one kept carrying the
     * backend token in clear on every request, which is the harm the fix was for.
     */
    @Test
    public void aStoredInsecureBackendUrlIsDroppedOnLoad() {
        for (String stored : new String[] {
                "http://my-box:8787", "my-worker.workers.dev", "https://user:pass@x", "ht tp://bad" }) {
            ClientSettings s = new ClientSettings();
            s.statsBackendUrl = stored;
            s.statsBackendToken = "user-token";
            s.sanitize();
            assertEquals("kept an unusable URL: " + stored, "", s.statsBackendUrl);
            BackendTarget t = s.backendTarget();
            assertFalse("the user token must not ride on " + stored, "user-token".equals(t.token));
        }
    }

    @Test
    public void aStoredHttpsBackendUrlSurvivesLoad() {
        ClientSettings s = new ClientSettings();
        s.statsBackendUrl = "https://my-own.example/";
        s.statsBackendToken = "user-token";
        s.sanitize();
        assertEquals("https://my-own.example", s.statsBackendUrl);
        assertEquals("user-token", s.backendTarget().token);
    }

    /** Session Stats hold key (2026-10-01): new defaults, and the removed In Game Only key drops. */
    @Test
    public void sessionStatsHoldKeyDefaultsAndInGameOnlyDrops() {
        ClientSettings fresh = new ClientSettings();
        assertFalse(fresh.sessionStatsHoldKey);
        assertEquals(0, fresh.sessionStatsKeyCode);

        ClientSettings old = GSON.fromJson("{\"sessionStatsEnabled\":true,\"sessionStatsInGameOnly\":true,\"guiSize\":1}",
                ClientSettings.class);
        old.sanitize();
        assertTrue(old.sessionStatsEnabled);
        assertFalse(old.sessionStatsHoldKey);
        String out = GSON.toJson(old);
        assertFalse("the removed In Game Only key is gone", out.contains("sessionStatsInGameOnly"));

        ClientSettings bound = GSON.fromJson("{\"sessionStatsHoldKey\":true,\"sessionStatsKeyCode\":-97}",
                ClientSettings.class);
        bound.sanitize();
        ClientSettings back = GSON.fromJson(GSON.toJson(bound), ClientSettings.class);
        assertTrue(back.sessionStatsHoldKey);
        assertEquals(-97, back.sessionStatsKeyCode);

        ClientSettings bad = GSON.fromJson("{\"sessionStatsKeyCode\":9999}", ClientSettings.class);
        bad.sanitize();
        assertEquals("an unreadable key code resets to unbound", 0, bad.sessionStatsKeyCode);
    }

    /** Rewind: a config saved before it loads with Rewind and Record Games on and both keys unbound. */
    @Test
    public void rewindDefaultsForAConfigSavedBeforeIt() {
        ClientSettings old = GSON.fromJson("{\"guiSize\":1,\"autoGg\":true,\"sessionStatsKeyCode\":50}", ClientSettings.class);
        old.sanitize();
        assertTrue(old.rewind);
        assertTrue(old.rewindRecordGames);
        assertEquals(50, old.rewindGamesKept);
        assertEquals(0, old.rewindMarkerKey);
        assertEquals(0, old.rewindCleanViewKey);
        assertEquals("unrelated setting survives", 1, old.guiSize);
        assertEquals("the Session key is its own", 50, old.sessionStatsKeyCode);
        String out = GSON.toJson(old);
        assertTrue(out.contains("\"rewind\":true"));
        assertTrue(out.contains("\"rewindRecordGames\":true"));
        assertTrue(out.contains("\"rewindGamesKept\":50"));
        assertTrue(out.contains("\"rewindMarkerKey\":0"));
        assertTrue(out.contains("\"rewindCleanViewKey\":0"));

        ClientSettings off = GSON.fromJson("{\"rewind\":false,\"rewindRecordGames\":false,\"rewindMarkerKey\":50,"
                + "\"rewindCleanViewKey\":-97}", ClientSettings.class);
        off.sanitize();
        assertFalse(off.rewind);
        assertFalse(off.rewindRecordGames);
        for (int[] c : new int[][]{{10, 10}, {100, 100}, {110, 110}, {999, 110}, {3, 50}, {-5, 50}}) {
            ClientSettings kept = GSON.fromJson("{\"rewindGamesKept\":" + c[0] + "}", ClientSettings.class);
            kept.sanitize();
            assertEquals("stored " + c[0], c[1], kept.rewindGamesKept);
        }
        assertEquals(50, off.rewindMarkerKey);
        assertEquals(-97, off.rewindCleanViewKey);
        assertEquals(0, off.sessionStatsKeyCode);
    }

    /**
     * Rewind Export (TASK U4): the five export settings default to 1080p, 60, High, H.264, Chat on for a config saved
     * before them, out-of-list values reset, and the last used values round-trip through the config file.
     */
    @Test
    public void rewindExportSettingsDefaultResetAndRoundTrip() {
        ClientSettings old = GSON.fromJson("{\"guiSize\":1,\"rewind\":true}", ClientSettings.class);
        old.sanitize();
        assertEquals(1080, old.rewindExportHeight);
        assertEquals(60, old.rewindExportFps);
        assertEquals("high", old.rewindExportQuality);
        assertEquals("h264", old.rewindExportCodec);
        assertTrue(old.rewindExportChat);
        assertEquals("unrelated setting survives", 1, old.guiSize);

        ClientSettings bad = GSON.fromJson("{\"rewindExportHeight\":999,\"rewindExportFps\":75,"
                + "\"rewindExportQuality\":\"ultra\",\"rewindExportCodec\":\"vp9\",\"rewindExportChat\":false}",
                ClientSettings.class);
        bad.sanitize();
        assertEquals(1080, bad.rewindExportHeight);
        assertEquals(60, bad.rewindExportFps);
        assertEquals("high", bad.rewindExportQuality);
        assertEquals("h264", bad.rewindExportCodec);
        assertFalse(bad.rewindExportChat);

        ClientSettings used = new ClientSettings();
        used.rewindExportHeight = 2160;
        used.rewindExportFps = 240;
        used.rewindExportQuality = "max";
        used.rewindExportCodec = "hevc";
        used.rewindExportChat = false;
        String out = GSON.toJson(used);
        ClientSettings back = GSON.fromJson(out, ClientSettings.class);
        back.sanitize();
        assertEquals(2160, back.rewindExportHeight);
        assertEquals(240, back.rewindExportFps);
        assertEquals("max", back.rewindExportQuality);
        assertEquals("hevc", back.rewindExportCodec);
        assertFalse(back.rewindExportChat);
    }

    @Test
    public void fontDefaultsToMinecraftAndOnlyModernSwitchesIt() {
        ClientSettings s = new ClientSettings();
        s.sanitize();
        assertEquals("minecraft", s.guiFont);
        assertTrue(s.minecraftFont());
        ClientSettings modern = GSON.fromJson("{\"guiFont\":\"modern\"}", ClientSettings.class);
        modern.sanitize();
        assertFalse(modern.minecraftFont());
        ClientSettings odd = GSON.fromJson("{\"guiFont\":\"comic-sans\"}", ClientSettings.class);
        odd.sanitize();
        assertEquals("minecraft", odd.guiFont);
    }

    @Test
    public void aWhiteBlockOverlayStaysWhiteWhenTheOverlayTakesTheAccent() {
        ClientSettings white = GSON.fromJson("{\"settingsVersion\":3,\"blockOverlayColor\":" + 0x80FFFFFF + "}", ClientSettings.class);
        white.sanitize();
        assertTrue(white.blockOverlayWhite);
        assertEquals("the opacity survives", 0x80, white.blockOverlayColor >>> 24);
        ClientSettings red = GSON.fromJson("{\"settingsVersion\":3,\"blockOverlayColor\":" + 0xC0FF5555 + "}", ClientSettings.class);
        red.sanitize();
        assertFalse(red.blockOverlayWhite);
        ClientSettings fresh = new ClientSettings();
        fresh.sanitize();
        assertFalse("a fresh install takes the accent", fresh.blockOverlayWhite);
        // stamped files are never touched again: switching White off sticks
        ClientSettings off = GSON.fromJson("{\"settingsVersion\":4,\"blockOverlayColor\":" + 0x80FFFFFF + "}", ClientSettings.class);
        off.sanitize();
        assertFalse(off.blockOverlayWhite);
    }

    @Test
    public void theBlockOverlayKeepsTheColourItDrewInWhenItGetsItsOwn() {
        ClientSettings white = GSON.fromJson("{\"settingsVersion\":5,\"blockOverlayWhite\":true,\"guiAccent\":\"red\","
                + "\"blockOverlayColor\":" + 0xC04A90E2 + "}", ClientSettings.class);
        white.sanitize();
        assertEquals("white stays white, at its opacity", 0xC0FFFFFF, white.blockOverlayColor);
        ClientSettings accent = GSON.fromJson("{\"settingsVersion\":5,\"guiAccent\":\"red\","
                + "\"blockOverlayColor\":" + 0x404A90E2 + "}", ClientSettings.class);
        accent.sanitize();
        assertEquals("it followed the accent, so it takes the accent's colour", 0x40E5484D, accent.blockOverlayColor);
        ClientSettings fresh = new ClientSettings();
        fresh.sanitize();
        assertEquals("a fresh install starts on the default accent's colour", 0x80C0DCFF, fresh.blockOverlayColor);
        assertFalse(fresh.blockOverlayInGameOnly);
        // stamped files are never touched again: a picked colour sticks
        ClientSettings picked = GSON.fromJson("{\"settingsVersion\":6,\"blockOverlayWhite\":true,"
                + "\"blockOverlayColor\":" + 0x80123456 + "}", ClientSettings.class);
        picked.sanitize();
        assertEquals(0x80123456, picked.blockOverlayColor);
    }

    @Test
    public void theAccentIsANamedTokenOrAnyPickedColour() {
        ClientSettings picked = GSON.fromJson("{\"guiAccent\":\" #12ABcd \"}", ClientSettings.class);
        picked.sanitize();
        assertEquals("#12abcd", picked.guiAccent);
        assertEquals(0xFF12ABCD, GuiTheme.color(picked.guiAccent));
        assertEquals("a named accent from an older file still reads", 0xFFE5484D, GuiTheme.color("red"));
        ClientSettings junk = GSON.fromJson("{\"guiAccent\":\"#12abcz\"}", ClientSettings.class);
        junk.sanitize();
        assertEquals("pale-blue", junk.guiAccent);
        assertEquals("#00000a", GuiTheme.hexToken(0x00000A));
    }
}
