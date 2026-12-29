package com.bedwarsqol.config;

import com.bedwarsqol.feature.SessionHoldKey;
import com.bedwarsqol.gui.render.GuiTheme;
import com.bedwarsqol.hud.HudBackground;
import com.bedwarsqol.hud.HudPlacement;
import com.bedwarsqol.hud.OverlayItems;
import com.bedwarsqol.hud.TextModules;
import com.bedwarsqol.stats.BackendDefaults;
import com.bedwarsqol.stats.BackendTarget;
import com.bedwarsqol.stats.StatsBackendUrl;
import com.bedwarsqol.stats.StatsMode;
import org.lwjgl.input.Keyboard;

import java.util.LinkedHashMap;
import java.util.Map;

public class ClientSettings {

    /**
     * Stamp of the last {@link #migrate} pass. Gson leaves an absent member at its initialiser, so
     * a file written before the stamp existed reads 0 and migrates exactly once; a fresh instance
     * migrates as a no-op. Older builds ignore the key.
     */
    static final int CURRENT_SETTINGS_VERSION = 6;
    public int settingsVersion = 0;

    /**
     * HUD Size: 0 = small, 1 = medium, 2 = large. Changing it rescales every module (see
     * {@link #setHudSize}); a reset module gets this size.
     */
    public int defaultTextSize = 1;
    /** Size of the settings GUI panel. 0 = small, 1 = medium, 2 = large. */
    public int guiSize = 2;
    /**
     * GUI accent color token, pale-blue by default (see {@link GuiTheme.Accent}). The settings menu's accent; the HUD
     * uses it for headers, Map Info labels, units and pressed keys.
     */
    public String guiAccent = "pale-blue";
    /** Font of the settings menu and the HUD: {@code minecraft} (the game's own, the default) or {@code modern} (Inter). */
    public String guiFont = GuiTheme.FONT_MINECRAFT;

    public boolean potionStatusEnabled = false;
    /** Only render this HUD while in an active game, a Bed Wars or Duels match (off = render everywhere). */
    public boolean potionInGameOnly = false;
    public int potionHudX = 0;
    public int potionHudY = 0;
    public int potionHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float potionHudScale = 1.0f;

    public boolean armorTypeEnabled = false;
    public boolean armorInGameOnly = false;
    public int armorHudX = 0;
    public int armorHudY = 0;
    public int armorHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float armorHudScale = 1.0f;

    // --- BedWars HUDs (render everywhere unless their In Game Only is set) ---

    public boolean inventoryHudEnabled = false;
    public boolean inventoryInGameOnly = false;
    public int inventoryHudX = 0;
    public int inventoryHudY = 0;
    public int inventoryHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float inventoryHudScale = 1.0f;

    // One toggle controls both gen timers; each stays independently draggable below.
    public boolean genTimersEnabled = false;
    /**
     * Only render the gen timers while in an active BedWars game (off = render everywhere, reading
     * "--" until a game supplies spawn times, so a player can see the HUD is on).
     */
    public boolean genTimersInGameOnly = false;
    public int diamondTimerHudX = 0;
    public int diamondTimerHudY = 0;
    public int diamondTimerHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float diamondTimerHudScale = 1.0f;

    public int emeraldTimerHudX = 0;
    public int emeraldTimerHudY = 0;
    public int emeraldTimerHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float emeraldTimerHudScale = 1.0f;

    public boolean keystrokesEnabled = false;
    public boolean keystrokesInGameOnly = false;
    public int keystrokesHudX = 0;
    public int keystrokesHudY = 0;
    public int keystrokesHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float keystrokesHudScale = 1.0f;

    /** Session Stats: game + session tally (Game and Session blocks), on its panel while its Background is on. */
    public boolean sessionStatsEnabled = false;
    /** Hold Key to Show: the HUD stays hidden until {@link #sessionStatsKeyCode} is held. */
    public boolean sessionStatsHoldKey = false;
    /** Session Stats key: an LWJGL key code, a mouse button as button - 100, or 0 for unbound. */
    public int sessionStatsKeyCode = 0;
    public int sessionStatsHudX = 0;
    public int sessionStatsHudY = 0;
    public int sessionStatsHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float sessionStatsHudScale = 1.0f;

    /** Height Limit: map name, build limit (highest placeable Y) and blocks left below it, one row each. */
    public boolean heightLimitEnabled = false;
    public boolean heightLimitInGameOnly = false;
    public int heightLimitHudX = 0;
    public int heightLimitHudY = 0;
    public int heightLimitHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float heightLimitHudScale = 1.0f;

    /** Team Upgrades: your team's upgrades and trap queue in a Bed Wars game, on its panel while its Background is on. */
    public static final int TEAM_UPGRADES_COMPACT = 0;
    public static final int TEAM_UPGRADES_FULL = 1;
    public boolean teamUpgradesEnabled = false;
    /** {@link #TEAM_UPGRADES_COMPACT} (only what the team owns) or {@link #TEAM_UPGRADES_FULL} (every upgrade). */
    public int teamUpgradesLayout = TEAM_UPGRADES_COMPACT;
    public int teamUpgradesHudX = 0;
    public int teamUpgradesHudY = 0;
    public int teamUpgradesHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float teamUpgradesHudScale = 1.0f;

    /** FPS: the game's frames per second in a small box. */
    public boolean fpsEnabled = false;
    public int fpsHudX = 0;
    public int fpsHudY = 0;
    public int fpsHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float fpsHudScale = 1.0f;
    /** Draw the text in brackets ([150 FPS]), with or without its Background. */
    public boolean fpsBrackets = false;
    /** Where the word goes, a {@link TextModules.Label} ordinal: 0 After (150 FPS), 1 Before (FPS 150), 2 Off (150). */
    public int fpsLabel = 0;

    /** Spotify: the song playing in the Spotify app. No part of a song is ever stored here. */
    public boolean spotifyEnabled = false;
    public int spotifyHudX = 0;
    public int spotifyHudY = 0;
    public int spotifyHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float spotifyHudScale = 1.0f;

    /** CPS: left and right clicks per second in a small box. */
    public boolean cpsEnabled = false;
    public int cpsHudX = 0;
    public int cpsHudY = 0;
    public int cpsHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float cpsHudScale = 1.0f;
    public boolean cpsBrackets = false;
    public int cpsLabel = 0;

    /**
     * Ping: the measured latency to the server (status ping, {@code PingProbe}), else the tab-list value when above
     * 1, else "--".
     */
    public boolean pingEnabled = false;
    public int pingHudX = 0;
    public int pingHudY = 0;
    public int pingHudAnchor = HudPlacement.AUTO; // the default layout until moved
    public float pingHudScale = 1.0f;
    public boolean pingBrackets = false;
    public int pingLabel = 0;
    /** Ping's Update row: {@link #PING_UPDATE_NORMAL} (a probe every 10 s, default) or {@link #PING_UPDATE_FAST} (5 s). */
    public int pingUpdate = PING_UPDATE_NORMAL;
    public static final int PING_UPDATE_NORMAL = 0;
    public static final int PING_UPDATE_FAST = 1;

    /**
     * Per-item Background switch of every HUD item (the HUD modules and the scoreboard, chat and tab list), by HUD
     * item id: only items switched Off are stored, as {@code false}; an absent id is On. Gson leaves an absent member
     * at its initialiser, so a config saved before this existed loads with every Background On, with no
     * {@link #settingsVersion} step. The 0.16.3 per-module Background keys stay ignored.
     * Read and write through {@link #hudBackground} and {@link #setHudBackground}.
     */
    public Map<String, Boolean> hudBackgrounds = new LinkedHashMap<String, Boolean>();

    /**
     * Sub-pixel part of each moved HUD item's stored position, by HUD item id: {@code [fracX, fracY]}, each in
     * [-0.5, 0.5] GUI px. The int {@code ...HudX/Y} fields keep the rounded position, which is exactly what a build
     * without this map stores, so an older build (a channel switch or a rollback sharing this file) reads every item
     * within half a GUI pixel of where it was, ignores this key and drops it on its next save. A config without the
     * map loads exactly where it was: no {@link #settingsVersion} step. Read and written through
     * {@code HudModules.get/set}; an item at a whole position has no entry.
     */
    public Map<String, float[]> hudSubPixel = new LinkedHashMap<String, float[]>();

    /** On by default; every Hypixel-tab feature is inert unless connected to Hypixel. */
    public boolean playerStats = true;
    /** Nametag/tab stat overlays no longer have toggles — forced on with Player Stats (see sanitize). */
    public boolean playerStatsNametag = true;
    public boolean playerStatsTab = true;
    public boolean playerStatsShowRank = true;
    /**
     * Hovering a player's name in chat appends their stats to the hover card (lobby/queue/game): the game the
     * player is in (Bed Wars or Duels), else Bed Wars.
     */
    public boolean playerStatsChatHover = true;
    /** Chat Stats: prepend the sender's FKDR (or [New] for a never-played account) to their chat lines. */
    public boolean playerStatsChat = true;
    /**
     * The ONE stats display mode, for every surface that shows a player's Bedwars numbers (chat
     * bracket, hover card, tab list, nametags, denick line, launcher overlay).
     * {@code "auto"} follows the detected game mode (overall in the lobby); the fixed values
     * {@code overall}/{@code solo}/{@code doubles}/{@code threes}/{@code fours} always show that mode,
     * stamped on each number. Set with {@code /bw mode <...>}; vocabulary in
     * {@link com.bedwarsqol.stats.StatsMode}. The JSON key keeps its original chat-era name so an
     * existing file still loads.
     */
    public String chatStatsMode = "auto";
    /** When in an active Bedwars game, broadcast one condensed sweat line to party chat once. */
    public boolean statsSweatReport = true;

    /** Auto GG: say "gg" in chat once each time a BedWars game ends. */
    public boolean autoGg = true;

    /** Party Join Alert: red "Party Joined" in chat when a premade team queues a 2s/3s/4s game. */
    public boolean partyJoinAlert = true;

    /**
     * Split: a red "SPLIT 5..1" after a teammate's non-final death, then "SPLIT" until they are back; above the
     * crosshair near the home forge, over the forge farther out.
     */
    public boolean splitEnabled = true;
    /** The removed Crosshair Cue row's switch. No longer read; kept so old config files load. */
    public boolean splitHudCue = true;
    /** Split's Teammate Returning row: a yellow "CHECK" when a teammate comes back to base toward the forge. Off by default. */
    public boolean splitInbound = false;

    /** Rewind: the module switch; recording needs it and {@link #rewindRecordGames} both on. */
    public boolean rewind = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_ENABLED;
    /** Rewind's Record Games row. */
    public boolean rewindRecordGames = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_RECORD_GAMES;
    /** Rewind's Games Kept slider ({@link com.bedwarsqol.rewind.GamesKept}): 10 to 100, or 110 for unlimited. */
    public int rewindGamesKept = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_GAMES_KEPT;
    /** Rewind's Marker Key, encoded like {@link #sessionStatsKeyCode}; 0 = unbound. */
    public int rewindMarkerKey = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_MARKER_KEY;
    /** Rewind's Clean View Key, encoded like {@link #sessionStatsKeyCode}; 0 = unbound. Stored only, used from R3. */
    public int rewindCleanViewKey = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_CLEAN_VIEW_KEY;
    /** Rewind export (G10, G12, G42): the values last exported with; the first time 1080p, 60, High, H.264, Chat on. */
    public int rewindExportHeight = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_EXPORT_HEIGHT;
    public int rewindExportFps = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_EXPORT_FPS;
    /** {@code standard}, {@code high} or {@code max}. */
    public String rewindExportQuality = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_EXPORT_QUALITY;
    /** {@code h264} or {@code hevc}. */
    public String rewindExportCodec = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_EXPORT_CODEC;
    public boolean rewindExportChat = com.bedwarsqol.rewind.RewindDefaults.DEFAULT_EXPORT_CHAT;

    // --- Cobblify Chat (Ornithe; PLAN 2026-12-01 "Settings") ---

    /** Party Chat: {@code /cp} to Hypixel partymates who run Cobblify, and their {@code /cp} lines. On by default. */
    public boolean chatParty = true;
    /** Global Chat: {@code /cg} and every opted-in Cobblify player's {@code /cg} lines. Off by default. */
    public boolean chatGlobal = false;
    /**
     * A local relay for development and the smoke test ({@code http://127.0.0.1:<port>}). Only a loopback host is
     * ever used ({@code ChatUrl}); anything else is ignored. Empty: the relay next to the baked stats backend.
     */
    public String chatUrl = "";

    // --- Chat module ---

    /** Unlimited Chat: raise the vanilla 100-line chat history cap to 32,767 lines. */
    public boolean chatUnlimited = true;
    /**
     * Keep Chat History: stop the return to the main menu (server switches, disconnects) from wiping
     * chat within a session. F3+D still clears; nothing is written to disk.
     */
    public boolean chatKeepHistory = true;
    /**
     * Stack Spam Messages: collapse consecutive identical chat lines into one line with a gray (xN).
     * The counter is edited into the original line in place; absorbed repeats are still written to
     * the game log. Decorative lines (no letter or digit, e.g. Hypixel's separator bars) never stack.
     */
    public boolean chatStackSpam = true;
    /** Sub of Stack Spam: only stack when the repeat arrives within {@link #chatStackWindowSec} of the last. */
    public boolean chatStackTimeBased = true;
    /** Seconds a line stays stackable when time-based stacking is on (1-30). */
    public float chatStackWindowSec = 5.0f;
    /** Sub of Stack Spam: whitespace-only lines never stack and never break a stacking chain. */
    public boolean chatStackIgnoreBlanks = true;
    /** Chat Notifications: master toggle for the chat-driven sound alerts below. */
    public boolean chatNotifications = true;
    /** Sub: pling when another player's typed message contains your name (whole word). */
    public boolean chatNotifyMention = true;
    /** Sub: double pling when a teammate or party member says "inc"/"incoming" in an active Bedwars game. */
    public boolean chatNotifyInc = true;
    /** Sub: quick triple pling when a teammate or party member says "bed" in an active Bedwars game. */
    public boolean chatNotifyBed = true;
    /** Sub: low bass note when a teammate or party member says "bg" in an active Bedwars game. */
    public boolean chatNotifyBg = true;
    /** Copy Chat: right-click a chat line while chat is open to copy the full message to the clipboard. */
    public boolean chatCopy = true;
    /**
     * Longer Messages: raise the 1.8.9 chat cap from 100 to 256 characters (the modern-vanilla limit)
     * while connected to Hypixel. Applies to typing, pasting, and every message the mod sends.
     * See {@link com.bedwarsqol.feature.ChatLengthLimit}.
     */
    public boolean chatLongMessages = true;
    /** Send INC keybind: the "Send /pc INC" key (Controls menu) sends /pc INC with a 2s cooldown. */
    public boolean pcIncKey = true;

    /**
     * Nick Utils: master toggle for the nicked-player module. Detects Hypixel-nicked players entirely
     * client-side (see {@link com.bedwarsqol.feature.NickUtils}). On by default; inert off Hypixel.
     */
    public boolean nickUtils = true;

    /**
     * Nick Notify (sub-setting of {@link #nickUtils}): print "&lt;name&gt; is Nicked" once per nicked
     * player in the lobby/queue or game, and in the pregame queue for a player who types under a nick
     * (see {@link com.bedwarsqol.feature.QueueAlert}). On by default once Nick Utils is enabled.
     */
    public boolean nickNotify = true;

    /**
     * Auto Denick (sub-setting of {@link #nickUtils}): when a nick kept their own skin, decode the
     * Mojang-signed skin to reveal the real account and append "Real Name: &lt;realName&gt;". On by
     * default once Nick Utils is enabled.
     */
    public boolean autoDenick = true;

    /**
     * Tag Utils: master toggle for community cheater tags from Urchin (urchin.ws), resolved
     * server-side by the stats Worker (see {@link com.bedwarsqol.feature.UrchinAlert}). On by
     * default; inert off Hypixel. Off, or with Urchin off, the mod causes zero provider traffic and
     * shows no tags. Read the source through {@link #urchinOn()}.
     */
    public boolean tagUtils = true;
    /** Sub of Tag Utils: the Urchin source. The key predates Tag Utils, so a saved choice carries over. */
    public boolean urchinTags = true;
    /** Sub of Tag Utils: append the priority tag badge to the tab-list overlay. */
    public boolean tagBadgeTab = true;
    /** Sub of Tag Utils: append the priority tag badge above the in-game nametag. */
    public boolean tagBadgeNametag = true;
    /**
     * Sub of Tag Utils: one private chat line the first time a tagged player is seen each game, and in
     * the pregame queue for a player who types (see {@link com.bedwarsqol.feature.QueueAlert}).
     */
    public boolean tagChatAlert = true;
    /** Sub of Tag Utils: play a pling with the chat alert (cheater-type tags only). */
    public boolean tagAlertSound = true;

    // The per-source sub-options saved before settings v2, and the Seraph source (Seraph closed its
    // API in October 2026). migrate() reads them once and nulls them; Gson never writes a null
    // member, so they drop on the next save. A null seraphTags is the old default, on.
    Boolean urchinBadgeTab, urchinChatAlert, urchinAlertSound, urchinBadgeNametag;
    Boolean seraphTags, seraphBadgeTab, seraphChatAlert, seraphAlertSound, seraphBadgeNametag;

    /** Urchin is looked up and shown only while Tag Utils and its Urchin sub-option are both on. */
    public boolean urchinOn() {
        return tagUtils && urchinTags;
    }

    // A backend may be baked into the jar at build time via the cobblify-backend.properties
    // resource (see BackendDefaults / the generateBackendProperties Gradle task) — never commit a
    // real URL or token here. These fields hold only user overrides, set via
    // /cobblify statsurl <url> and (optionally) /cobblify statstoken <token>; the baked pair is
    // never written into them, so it is never persisted to cobblify.json, and the baked token
    // never pairs with a non-baked URL (see backendTarget()).
    /** No default in the field: empty = fall back to the baked backend, if any. */
    public static final String DEFAULT_STATS_BACKEND_URL = "";
    /** User-override base URL of the stats Worker. Empty = use the baked backend (stats disabled
     *  when none is baked either). */
    public String statsBackendUrl = DEFAULT_STATS_BACKEND_URL;
    /** No default token. */
    public static final String DEFAULT_STATS_BACKEND_TOKEN = "";
    /** Optional user secret sent as the {@code X-BedwarsQol-Token} header, matching the Worker's
     *  STATS_TOKEN secret. Only ever accompanies a user-set URL. Empty = send no token. */
    public String statsBackendToken = DEFAULT_STATS_BACKEND_TOKEN;

    /** The URL/token pair to use for the stats backend, resolved atomically.
     *  User-set URL wins and is only ever paired with the user's own token;
     *  the baked token is only ever paired with the baked URL. */
    public BackendTarget backendTarget() {
        String u = statsBackendUrl == null ? "" : statsBackendUrl.trim();
        if (!u.isEmpty()) return new BackendTarget(u, statsBackendToken == null ? "" : statsBackendToken.trim());
        return new BackendTarget(BackendDefaults.url(), BackendDefaults.token());
    }

    public int settingsKeyCode = Keyboard.KEY_RSHIFT;

    /**
     * Suppress the hardcoded Esc -> pause-menu open while in-world, so an accidental tap in combat no
     * longer opens the menu (or fumbles onward into Options/Language). Esc still closes open screens;
     * the menu can be reopened via the "Open Game Menu" KeyBinding in Minecraft's Controls menu.
     */
    public boolean suppressEscMenu = false;

    // --- Visual / gameplay tweaks ---

    /** Custom highlight on the block you're looking at. */
    public boolean blockOverlayEnabled = false;
    public int blockOverlayColor = 0x80C0DCFF;  // ARGB: the highlight's own colour, its alpha the Opacity
    /** Draw the overlay white instead of in the accent. */
    public boolean blockOverlayWhite = false;
    /** Draw the highlight only during a Bed Wars game; elsewhere the vanilla outline shows. */
    public boolean blockOverlayInGameOnly = false;
    public int blockOverlayStyle = 2;           // 0 = outline, 1 = fill, 2 = both
    public boolean blockOverlaySeeThrough = false;
    public float blockOverlayLineWidth = 2.0f;

    /** Fullbright: the world drawn at full brightness. */
    public boolean fullbright = com.bedwarsqol.feature.FullbrightRules.DEFAULT_ENABLED;
    /** Item Physics: dropped items lie flat and tumble. */
    public boolean itemPhysics = com.bedwarsqol.feature.ItemPhysicsRules.DEFAULT_ENABLED;
    /** 1.7 Animations and its rows; a row applies only while the module is on. */
    public boolean oldAnimations = com.bedwarsqol.feature.OldAnimRules.DEFAULT_ENABLED;
    public boolean oaBlockHit = com.bedwarsqol.feature.OldAnimRules.DEFAULT_BLOCK_HIT;
    public boolean oaItemPosition = com.bedwarsqol.feature.OldAnimRules.DEFAULT_ITEM_POSITION;
    public boolean oaSmoothSneak = com.bedwarsqol.feature.OldAnimRules.DEFAULT_SMOOTH_SNEAK;
    public boolean oaHearts = com.bedwarsqol.feature.OldAnimRules.DEFAULT_HEARTS;
    public boolean oaRedArmor = com.bedwarsqol.feature.OldAnimRules.DEFAULT_RED_ARMOR;
    /** Particles and its rows; a row applies only while the module is on. */
    public boolean particles = com.bedwarsqol.feature.ParticleRules.DEFAULT_ENABLED;
    public boolean ptAlwaysCrit = com.bedwarsqol.feature.ParticleRules.DEFAULT_ALWAYS_CRIT;
    public boolean ptHideOwnPotion = com.bedwarsqol.feature.ParticleRules.DEFAULT_HIDE_OWN_POTION;
    public boolean ptHideBlockBreak = com.bedwarsqol.feature.ParticleRules.DEFAULT_HIDE_BLOCK_BREAK;
    /** Crit and sharpness particles per hit, 1 to 3. */
    public int ptMultiplier = com.bedwarsqol.feature.ParticleRules.DEFAULT_MULTIPLIER;
    /** Motion Blur: the world smears along the camera's turn. */
    public boolean motionBlur = com.bedwarsqol.feature.MotionBlurRules.DEFAULT_ENABLED;
    /** Motion Blur's Strength, 1 to 9; 5 matches PolyBlur's default. */
    public int mbStrength = com.bedwarsqol.feature.MotionBlurRules.DEFAULT_STRENGTH;

    /** Center-screen countdown for nearby primed TNT. */
    public boolean tntFuseEnabled = false;
    public int tntFuseRadius = 10;

    /**
     * Practice, labelled "Clutch Practice" before (singleplayer only): throwable fire charges and a void
     * reset to the last solid ground; it hands out no items. Inert on any multiplayer server. The key keeps
     * its old name so a saved on/off carries over.
     */
    public boolean clutchPractice = false;
    /** Sub of Practice: fireballs break blocks by blast resistance; glass, end stone hold. */
    public boolean clutchBlockDamage = false;

    /** Combo Counter: the number of hits landed in a row, beside the hit player. */
    public boolean comboCounter = false;
    /** Percent of the size the numbers were drawn for. */
    public int comboSize = 50;
    /** A W key beside the number of a hit that was a W tap. */
    public boolean comboWTaps = true;
    /** W Tap Sound: a ding for every W tap that works. */
    public boolean wTapSound = false;
    /** The same four as one module, "Feedback", in the 0.22.0 dev builds up to 164. Read once by {@link #migrate}, then null. */
    Boolean feedback, fbWTap, fbCombo;
    Integer fbComboSize;

    /**
     * Zoom: holding the "Zoom" key (default C, rebindable in Controls) divides the FOV by
     * {@link com.bedwarsqol.feature.CameraRules#ZOOM_FACTOR}; this turns the key on or off.
     */
    public boolean zoomEnabled = com.bedwarsqol.feature.CameraRules.DEFAULT_ZOOM_ENABLED;
    /** No Hurt Cam: skip the camera tilt when you take damage. */
    public boolean noHurtCam = com.bedwarsqol.feature.CameraRules.DEFAULT_NO_HURT_CAM;
    /** Dynamic FOV: off keeps the field of view fixed while sprinting, with Speed and with bows. */
    public boolean dynamicFov = com.bedwarsqol.feature.CameraRules.DEFAULT_DYNAMIC_FOV;
    /** Own Nametag: your own name tag above your head in third person, as other players see it. */
    public boolean ownNametag = com.bedwarsqol.feature.NametagRules.DEFAULT_OWN_NAMETAG;
    /**
     * Toggle Sprint: the "Toggle Sprint" key (default G, rebindable in Controls) toggles
     * sprint; this turns the key on or off. {@link #toggleSprintOn} is the toggle itself, kept across restarts.
     */
    public boolean toggleSprintEnabled = com.bedwarsqol.feature.SprintRules.DEFAULT_TOGGLE_SPRINT_ENABLED;
    public boolean toggleSprintOn = false;

    /** First-person held-item position offset (X/Y/Z, eye space) + size scale, gated by the master toggle. */
    public boolean handPositionEnabled = false;
    public float handPosX = 0f;
    public float handPosY = 0f;
    public float handPosZ = 0f;
    public float handScale = 1.0f;

    // --- The scoreboard, chat and tab list as HUD items: placed and corner-resized in Edit HUD ---
    // AUTO keeps vanilla's spot (scaled about vanilla's anchor). HUD Size does not rescale them.

    public int scoreboardHudX = 0;
    public int scoreboardHudY = 0;
    public int scoreboardHudAnchor = HudPlacement.AUTO; // vanilla's right-middle until moved
    public float scoreboardHudScale = OverlayItems.DEFAULT_SCALE;
    /** Edit HUD's Hide for the sidebar scoreboard: hidden = vanilla's sidebar is not drawn. */
    public boolean scoreboardHudEnabled = true;

    public int tabListHudX = 0;
    public int tabListHudY = 0;
    public int tabListHudAnchor = HudPlacement.AUTO; // vanilla's top centre until moved
    public float tabListHudScale = OverlayItems.DEFAULT_SCALE;

    public int chatHudX = 0;
    public int chatHudY = 0;
    public int chatHudAnchor = HudPlacement.AUTO; // vanilla's bottom left until moved
    public float chatHudScale = OverlayItems.DEFAULT_SCALE;

    // The Scoreboard Size and Tab List Size rows (0 = small, 1 = medium, 2 = large) saved before the
    // three became HUD items. migrate() turns a saved one into its item's scale once and nulls it;
    // Gson never writes a null member, so the key drops on the next save.
    Integer scoreboardSize, styledTabListSize;
    /** Hide the server-sent header/footer text above and below the tab player list. */
    public boolean tabHideHeaderFooter = false;

    /**
     * One-time config upgrades, stamped by {@link #settingsVersion}.
     * <ul>
     * <li>v1: the right-anchored HUDs (session stats, diamond/emerald timers) shipped with
     * {@code X = +5}, which places the box 5 GUI px past the right screen edge. A box still at the
     * shipped value on the top-right anchor moves to {@code -5}; anything the user moved is kept.</li>
     * <li>v2: Tag Utils replaced the Urchin Tags and Seraph Tags modules. It starts on if either source
     * was on, and the sources keep their own keys. Each shared sub-option starts on if it was on for a
     * source that was on (for either source when neither was).</li>
     * <li>v3: HUD modules get a default layout worked out from their sizes, so they never overlap at
     * any HUD Size. A module still at its exact old default spot moves into it; anything the user
     * moved is kept.</li>
     * <li>v4: Block Overlay takes the accent instead of its own colour; an overlay that was white stays white.</li>
     * <li>v5: Seraph closed its API (October 2026). Its saved keys ({@code seraphTags} and the
     * pre-v2 {@code seraph*} sub-options) are dropped; nothing else changes. The v2 step above still
     * reads them for a file older than v2.</li>
     * <li>v6: Block Overlay has its own colour. It takes the one it drew in (white with the old White switch,
     * else the accent it followed), and the accent itself may now be any {@code #rrggbb}.</li>
     * </ul>
     */
    void migrate() {
        if (settingsVersion < 1) {
            if (sessionStatsHudAnchor == 2 && sessionStatsHudX == 5) sessionStatsHudX = -5;
            if (diamondTimerHudAnchor == 2 && diamondTimerHudX == 5) diamondTimerHudX = -5;
            if (emeraldTimerHudAnchor == 2 && emeraldTimerHudX == 5) emeraldTimerHudX = -5;
        }
        if (settingsVersion < 2) {
            boolean urchin = urchinTags, seraph = seraphTags == null || seraphTags;
            tagUtils = urchin || seraph;
            tagBadgeTab = carried(urchin, urchinBadgeTab, seraph, seraphBadgeTab);
            tagBadgeNametag = carried(urchin, urchinBadgeNametag, seraph, seraphBadgeNametag);
            tagChatAlert = carried(urchin, urchinChatAlert, seraph, seraphChatAlert);
            tagAlertSound = carried(urchin, urchinAlertSound, seraph, seraphAlertSound);
        }
        if (settingsVersion < 3) {
            if (atDefault(potionHudX, potionHudY, potionHudAnchor, 5, 5, 0)) potionHudAnchor = HudPlacement.AUTO;
            if (atDefault(armorHudX, armorHudY, armorHudAnchor, 5, 34, 0)) armorHudAnchor = HudPlacement.AUTO;
            if (atDefault(keystrokesHudX, keystrokesHudY, keystrokesHudAnchor, -10, -20, 8)) keystrokesHudAnchor = HudPlacement.AUTO;
            if (atDefault(inventoryHudX, inventoryHudY, inventoryHudAnchor, 5, 5, 6)) inventoryHudAnchor = HudPlacement.AUTO;
            if (atDefault(diamondTimerHudX, diamondTimerHudY, diamondTimerHudAnchor, -5, 5, 2)) diamondTimerHudAnchor = HudPlacement.AUTO;
            if (atDefault(emeraldTimerHudX, emeraldTimerHudY, emeraldTimerHudAnchor, -5, 27, 2)) emeraldTimerHudAnchor = HudPlacement.AUTO;
            if (atDefault(sessionStatsHudX, sessionStatsHudY, sessionStatsHudAnchor, -5, 60, 2)) sessionStatsHudAnchor = HudPlacement.AUTO;
            if (atDefault(heightLimitHudX, heightLimitHudY, heightLimitHudAnchor, 5, 5, 3)) heightLimitHudAnchor = HudPlacement.AUTO;
        }
        if (settingsVersion < 4) blockOverlayWhite = (blockOverlayColor & 0xFFFFFF) == 0xFFFFFF;
        if (settingsVersion < 6) {
            // the highlight keeps the colour it drew in: white, or the accent it followed
            int rgb = blockOverlayWhite ? 0xFFFFFF : GuiTheme.color(guiAccent) & 0xFFFFFF;
            blockOverlayColor = (blockOverlayColor & 0xFF000000) | rgb;
        }
        // Outside the version steps (no settingsVersion bump): a saved Size row becomes the item's scale
        // whenever it is present, the same on-screen size it drew at.
        if (scoreboardSize != null) scoreboardHudScale = OverlayItems.legacySizeScale(scoreboardSize);
        if (styledTabListSize != null) tabListHudScale = OverlayItems.legacySizeScale(styledTabListSize);
        scoreboardSize = styledTabListSize = null;
        if (feedback != null) {
            comboCounter = feedback && (fbCombo == null || fbCombo);
            wTapSound = feedback && (fbWTap == null || fbWTap);
            // never switched on: a size nobody saw is not a choice
            if (fbComboSize != null && (feedback || fbComboSize != 100)) comboSize = fbComboSize;
        }
        feedback = fbWTap = fbCombo = null;
        fbComboSize = null;
        urchinBadgeTab = urchinChatAlert = urchinAlertSound = urchinBadgeNametag = null;
        seraphTags = null;
        seraphBadgeTab = seraphChatAlert = seraphAlertSound = seraphBadgeNametag = null;
        settingsVersion = CURRENT_SETTINGS_VERSION;
    }

    private static boolean atDefault(int x, int y, int anchor, int oldX, int oldY, int oldAnchor) {
        return x == oldX && y == oldY && anchor == oldAnchor;
    }

    /**
     * One v1 per-source sub-option, carried into its shared v2 one. Only the sources that were on
     * count, unless neither was; an absent value is the old default, on.
     */
    private static boolean carried(boolean urchinWasOn, Boolean urchin, boolean seraphWasOn, Boolean seraph) {
        boolean u = urchin == null || urchin;
        boolean s = seraph == null || seraph;
        if (!urchinWasOn && !seraphWasOn) return u || s;
        return (urchinWasOn && u) || (seraphWasOn && s);
    }

    public void sanitize() {
        migrate();
        defaultTextSize = clamp(defaultTextSize, 0, 2);
        guiSize = clamp(guiSize, 0, 2);
        guiAccent = GuiTheme.normalizeToken(guiAccent);
        guiFont = GuiTheme.normalizeFont(guiFont);
        potionHudAnchor = clamp(potionHudAnchor, HudPlacement.AUTO, 8);
        armorHudAnchor = clamp(armorHudAnchor, HudPlacement.AUTO, 8);
        if (potionHudScale < 0.3f || potionHudScale > 10.0f) potionHudScale = defaultTextSizeScale();
        if (armorHudScale < 0.3f || armorHudScale > 10.0f) armorHudScale = defaultTextSizeScale();

        inventoryHudAnchor = clamp(inventoryHudAnchor, HudPlacement.AUTO, 8);
        if (inventoryHudScale < 0.3f || inventoryHudScale > 10.0f) inventoryHudScale = defaultTextSizeScale();
        diamondTimerHudAnchor = clamp(diamondTimerHudAnchor, HudPlacement.AUTO, 8);
        if (diamondTimerHudScale < 0.3f || diamondTimerHudScale > 10.0f) diamondTimerHudScale = defaultTextSizeScale();
        emeraldTimerHudAnchor = clamp(emeraldTimerHudAnchor, HudPlacement.AUTO, 8);
        if (emeraldTimerHudScale < 0.3f || emeraldTimerHudScale > 10.0f) emeraldTimerHudScale = defaultTextSizeScale();
        keystrokesHudAnchor = clamp(keystrokesHudAnchor, HudPlacement.AUTO, 8);
        if (keystrokesHudScale < 0.3f || keystrokesHudScale > 10.0f) keystrokesHudScale = defaultTextSizeScale();
        sessionStatsHudAnchor = clamp(sessionStatsHudAnchor, HudPlacement.AUTO, 8);
        if (!SessionHoldKey.isValidBinding(sessionStatsKeyCode)) sessionStatsKeyCode = 0;
        rewindGamesKept = com.bedwarsqol.rewind.GamesKept.clean(rewindGamesKept);
        if (!SessionHoldKey.isValidBinding(rewindMarkerKey)) rewindMarkerKey = 0;
        if (!SessionHoldKey.isValidBinding(rewindCleanViewKey)) rewindCleanViewKey = 0;
        com.bedwarsqol.rewind.export.ExportSettings export = com.bedwarsqol.rewind.export.ExportSettings.of(
                rewindExportHeight, rewindExportFps, rewindExportQuality, rewindExportCodec, rewindExportChat);
        rewindExportHeight = export.height();
        rewindExportFps = export.fps();
        rewindExportQuality = export.quality();
        rewindExportCodec = export.codec();
        if (sessionStatsHudScale < 0.3f || sessionStatsHudScale > 10.0f) sessionStatsHudScale = defaultTextSizeScale();
        heightLimitHudAnchor = clamp(heightLimitHudAnchor, HudPlacement.AUTO, 8);
        if (heightLimitHudScale < 0.3f || heightLimitHudScale > 10.0f) heightLimitHudScale = defaultTextSizeScale();
        spotifyHudAnchor = clamp(spotifyHudAnchor, HudPlacement.AUTO, 8);
        if (spotifyHudScale < 0.3f || spotifyHudScale > 10.0f) spotifyHudScale = defaultTextSizeScale();
        fpsHudAnchor = clamp(fpsHudAnchor, HudPlacement.AUTO, 8);
        if (fpsHudScale < 0.3f || fpsHudScale > 10.0f) fpsHudScale = defaultTextSizeScale();
        cpsHudAnchor = clamp(cpsHudAnchor, HudPlacement.AUTO, 8);
        if (cpsHudScale < 0.3f || cpsHudScale > 10.0f) cpsHudScale = defaultTextSizeScale();
        pingHudAnchor = clamp(pingHudAnchor, HudPlacement.AUTO, 8);
        if (pingHudScale < 0.3f || pingHudScale > 10.0f) pingHudScale = defaultTextSizeScale();
        scoreboardHudAnchor = clamp(scoreboardHudAnchor, HudPlacement.AUTO, 8);
        scoreboardHudScale = overlayScale(scoreboardHudScale);
        tabListHudAnchor = clamp(tabListHudAnchor, HudPlacement.AUTO, 8);
        tabListHudScale = overlayScale(tabListHudScale);
        chatHudAnchor = clamp(chatHudAnchor, HudPlacement.AUTO, 8);
        chatHudScale = overlayScale(chatHudScale);
        hudBackgrounds = HudBackground.sanitized(hudBackgrounds);
        hudSubPixel = sanitizedSubPixel(hudSubPixel);
        if (teamUpgradesLayout != TEAM_UPGRADES_FULL) teamUpgradesLayout = TEAM_UPGRADES_COMPACT;
        fpsLabel = TextModules.Label.of(fpsLabel).ordinal();
        cpsLabel = TextModules.Label.of(cpsLabel).ordinal();
        pingLabel = TextModules.Label.of(pingLabel).ordinal();
        if (pingUpdate != PING_UPDATE_FAST) pingUpdate = PING_UPDATE_NORMAL;
        teamUpgradesHudAnchor = clamp(teamUpgradesHudAnchor, HudPlacement.AUTO, 8);
        if (teamUpgradesHudScale < 0.3f || teamUpgradesHudScale > 10.0f) teamUpgradesHudScale = defaultTextSizeScale();

        blockOverlayStyle = clamp(blockOverlayStyle, 0, 2);
        if (blockOverlayLineWidth < 0.5f || blockOverlayLineWidth > 10.0f) blockOverlayLineWidth = 2.0f;
        tntFuseRadius = clamp(tntFuseRadius, 1, 64);
        ptMultiplier = com.bedwarsqol.feature.ParticleRules.clampMultiplier(ptMultiplier);
        mbStrength = com.bedwarsqol.feature.MotionBlurRules.clampStrength(mbStrength);
        comboSize = clamp(comboSize, 25, 100);
        chatStackWindowSec = clampf(chatStackWindowSec, 1.0f, 30.0f);

        handPosX = clampf(handPosX, -1.0f, 1.0f);
        handPosY = clampf(handPosY, -1.0f, 1.0f);
        handPosZ = clampf(handPosZ, -1.0f, 1.0f);
        handScale = clampf(handScale, 0.5f, 2.0f);

        chatStatsMode = StatsMode.normalize(chatStatsMode);

        if (statsBackendUrl == null) statsBackendUrl = "";
        // Only ever hold a URL the command would accept today. A build before the https-only rule
        // saved whatever was typed, and an http:// one would keep sending the token in clear on
        // every request; dropping it here falls back to the baked backend, or to none.
        statsBackendUrl = StatsBackendUrl.normalizeOrEmpty(statsBackendUrl);
        if (statsBackendToken == null) statsBackendToken = "";
        statsBackendToken = statsBackendToken.trim();
        chatUrl = chatUrl == null ? "" : chatUrl.trim();
        if (settingsKeyCode < 0) settingsKeyCode = Keyboard.KEY_RSHIFT;
    }

    /**
     * A fresh copy of {@code in} without entries Gson or a hand edit could leave broken: a null key or value, not two
     * values, a value that is not finite (Gson cannot write NaN) or outside [-0.5, 0.5]. Unknown ids are kept, so a
     * newer build's items survive a round trip.
     */
    private static Map<String, float[]> sanitizedSubPixel(Map<String, float[]> in) {
        Map<String, float[]> out = new LinkedHashMap<String, float[]>();
        if (in == null) return out;
        for (Map.Entry<String, float[]> e : in.entrySet()) {
            float[] f = e.getValue();
            if (e.getKey() == null || f == null || f.length != 2) continue;
            if (!subPixelPart(f[0]) || !subPixelPart(f[1])) continue;
            out.put(e.getKey(), new float[]{f[0], f[1]});
        }
        return out;
    }

    private static boolean subPixelPart(float v) {
        return v >= -0.5f && v <= 0.5f; // false for NaN
    }

    /** An overlay item's scale, or its default when out of range (overlays do not follow HUD Size). */
    private static float overlayScale(float scale) {
        return scale < 0.3f || scale > 10.0f || Float.isNaN(scale) ? OverlayItems.DEFAULT_SCALE : scale;
    }

    /** Whether HUD item {@code itemId} draws its background (true unless switched Off). */
    public boolean hudBackground(String itemId) {
        return HudBackground.on(hudBackgrounds, itemId);
    }

    /** Switches HUD item {@code itemId}'s background; On removes its entry. */
    public void setHudBackground(String itemId, boolean on) {
        if (hudBackgrounds == null) hudBackgrounds = new LinkedHashMap<String, Boolean>();
        HudBackground.set(hudBackgrounds, itemId, on);
    }

    /** Whether the menu and the HUD use Minecraft's font. */
    public boolean minecraftFont() {
        return GuiTheme.FONT_MINECRAFT.equals(guiFont);
    }

    public float defaultTextSizeScale() {
        switch (defaultTextSize) {
            case 0: return 0.75f;
            case 2: return 1.5f;
            default: return 1.0f;
        }
    }

    /**
     * Sets HUD Size and rescales every module by the same factor, so a module the player made bigger
     * or smaller than the rest stays that way.
     */
    public void setHudSize(int size) {
        float from = defaultTextSizeScale();
        defaultTextSize = clamp(size, 0, 2);
        float factor = defaultTextSizeScale() / from;
        potionHudScale = rescaled(potionHudScale, factor);
        armorHudScale = rescaled(armorHudScale, factor);
        inventoryHudScale = rescaled(inventoryHudScale, factor);
        diamondTimerHudScale = rescaled(diamondTimerHudScale, factor);
        emeraldTimerHudScale = rescaled(emeraldTimerHudScale, factor);
        keystrokesHudScale = rescaled(keystrokesHudScale, factor);
        sessionStatsHudScale = rescaled(sessionStatsHudScale, factor);
        heightLimitHudScale = rescaled(heightLimitHudScale, factor);
        spotifyHudScale = rescaled(spotifyHudScale, factor);
        fpsHudScale = rescaled(fpsHudScale, factor);
        cpsHudScale = rescaled(cpsHudScale, factor);
        pingHudScale = rescaled(pingHudScale, factor);
        teamUpgradesHudScale = rescaled(teamUpgradesHudScale, factor);
    }

    private static float rescaled(float scale, float factor) {
        float s = Math.round(scale * factor * 1000f) / 1000f;
        return Math.max(0.3f, Math.min(10f, s));
    }

    public void save() {
        sanitize();
        SettingsManager.save(this);
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        return Math.min(value, max);
    }

    private static float clampf(float value, float min, float max) {
        if (value < min) return min;
        return Math.min(value, max);
    }
}
