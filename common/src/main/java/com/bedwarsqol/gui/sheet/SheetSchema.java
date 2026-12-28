package com.bedwarsqol.gui.sheet;


import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.FeedbackRules;
import com.bedwarsqol.feature.MotionBlurRules;
import com.bedwarsqol.feature.ParticleRules;
import com.bedwarsqol.gui.render.GuiTheme;
import com.bedwarsqol.hud.TextModules;
import com.bedwarsqol.rewind.GamesKept;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Everything the settings sheet lists: categories, modules, their rows and the Settings page sections, in the
 * approved prototype's order and copy ({@code CATS} in its {@code app.js}). The sheet shows the modules and rows its
 * {@link SheetValues} has.
 */
public final class SheetSchema {

    private SheetSchema() {
    }

    public enum Kind { TOGGLE, SEG, COLOR, SLIDER, KEY, ACTION }

    /**
     * Where a value keeps itself: how a switch ({@code Boolean}), slider ({@code Double}) or colour ({@code Integer})
     * reads it from the settings and writes it back.
     */
    public static final class Stored<T> {
        private final Function<ClientSettings, T> get;
        private final BiConsumer<ClientSettings, T> set;

        private Stored(Function<ClientSettings, T> get, BiConsumer<ClientSettings, T> set) {
            this.get = get;
            this.set = set;
        }

        public T get(ClientSettings c) { return get.apply(c); }

        public void set(ClientSettings c, T value) { set.accept(c, value); }
    }

    /** A choice row's write: the option picked and its index in the row's options. */
    private interface Pick {
        void set(ClientSettings c, int index, String option);
    }

    /** Where a choice row keeps its value: its read gives the option shown, its write gets the option picked. */
    public static final class StoredChoice {
        private final Function<ClientSettings, String> get;
        private final Pick set;

        private StoredChoice(Function<ClientSettings, String> get, Pick set) {
            this.get = get;
            this.set = set;
        }

        public String get(ClientSettings c) { return get.apply(c); }

        public void set(ClientSettings c, int index, String option) { set.set(c, index, option); }
    }

    public static final class Row {
        public final String id;
        public final Kind kind;
        public final String name;
        public final String desc;
        public final String kw;
        String[] opts = new String[0];
        int[] colors = new int[0];
        double min, max, step;
        int decimals;
        String unit = "";
        /** What a slider's last stop reads instead of its number; null for a slider of numbers only. */
        String lastStop;
        String dep, reason, label;
        boolean confirm;
        /** The HUD item a Background row switches; null for every other row. */
        String hudItem;
        /** Where a toggle row keeps its value; null for a Background row and every other kind. */
        Stored<Boolean> flag;
        /** Where a choice row keeps its value; null for every other kind. */
        StoredChoice choice;
        /** Where a slider row keeps its value; null for every other kind. */
        Stored<Double> number;
        /** Where a colour row keeps its value; null for every other kind. */
        Stored<Integer> tint;
        Module module;
        Section section;
        Category category;

        Row(String id, Kind kind, String name, String desc, String kw) {
            this.id = id;
            this.kind = kind;
            this.name = name;
            this.desc = desc;
            this.kw = kw;
        }

        public String[] options() { return opts; }
        public int[] colors() { return colors; }
        public double min() { return min; }
        public double max() { return max; }
        public double step() { return step; }
        public int decimals() { return decimals; }
        public String unit() { return unit; }
        /** What this slider's last stop reads instead of its number, or null. */
        public String lastStop() { return lastStop; }
        /** Row id this row depends on (it is disabled while that toggle is off), or null. */
        public String dep() { return dep; }
        public String reason() { return reason; }
        /** Button text of an action row. */
        public String label() { return label; }
        /** An action that asks for a second press. */
        public boolean confirm() { return confirm; }
        /** The HUD item id this Background row switches, or null if it is not a Background row. */
        public String hudItem() { return hudItem; }
        /** Where this toggle row keeps its value, or null if it is not a toggle or is a Background row. */
        public Stored<Boolean> flag() { return flag; }
        /** Where this choice row keeps its value, or null if it is not a choice. */
        public StoredChoice choice() { return choice; }
        /** Where this slider row keeps its value, or null if it is not a slider. */
        public Stored<Double> number() { return number; }
        /** Where this colour row keeps its value, or null if it is not a colour. */
        public Stored<Integer> tint() { return tint; }
        public Module module() { return module; }
        public Section section() { return section; }
        public Category category() { return category; }
    }

    public static final class Module {
        public final String id, name, desc, kw;
        public final List<Row> rows;
        Category category;
        /** The HUD item a Background module switches with its own toggle; null for every other module. */
        String hudItem;
        /** Where this module's on/off switch keeps its value; null for a Background module. */
        Stored<Boolean> flag;

        Module(String id, String name, String desc, String kw, Row... rows) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.kw = kw;
            List<Row> list = new ArrayList<Row>();
            for (Row r : rows) {
                r.module = this;
                list.add(r);
            }
            this.rows = Collections.unmodifiableList(list);
        }

        public Category category() { return category; }
        /** The HUD item id this Background module switches, or null if it is not one. */
        public String hudItem() { return hudItem; }
        /** Where this module's on/off switch keeps its value, or null for a Background module. */
        public Stored<Boolean> flag() { return flag; }
    }

    public static final class Section {
        /** Shown as a header row; null for a section without one. */
        public final String name;
        public final List<Row> rows;
        Category category;

        Section(String name, Row... rows) {
            this.name = name;
            List<Row> list = new ArrayList<Row>();
            for (Row r : rows) {
                r.section = this;
                list.add(r);
            }
            this.rows = Collections.unmodifiableList(list);
        }

        public Category category() { return category; }
    }

    public static final class Category {
        public final String id, name;
        public final List<Module> modules;
        public final List<Section> sections;

        Category(String id, String name, Module[] modules, Section[] sections) {
            this.id = id;
            this.name = name;
            List<Module> ms = new ArrayList<Module>();
            for (Module m : modules) {
                m.category = this;
                for (Row r : m.rows) r.category = this;
                ms.add(m);
            }
            List<Section> ss = new ArrayList<Section>();
            for (Section s : sections) {
                s.category = this;
                for (Row r : s.rows) r.category = this;
                ss.add(s);
            }
            this.modules = Collections.unmodifiableList(ms);
            this.sections = Collections.unmodifiableList(ss);
        }

        public boolean isSettings() {
            return !sections.isEmpty();
        }
    }

    // ------------------------------------------------------------------ builders

    // Used by the rows' storage below; declared before the static block that builds the rows.
    private static final String[] SIZES = {"Small", "Medium", "Large"};
    private static final int[] TNT_RADII = {5, 10, 15, 20, 30};

    /** A value's storage from its read and its write. */
    private static <T> Stored<T> stored(Function<ClientSettings, T> get, BiConsumer<ClientSettings, T> set) {
        return new Stored<T>(get, set);
    }

    /** A choice row's storage from its read and its write. */
    private static StoredChoice stored(Function<ClientSettings, String> get, Pick set) {
        return new StoredChoice(get, set);
    }

    private static Row toggle(String id, String name, String desc, Stored<Boolean> flag) {
        return toggle(id, name, desc, null, flag);
    }

    private static Row toggle(String id, String name, String desc, String kw, Stored<Boolean> flag) {
        Row r = new Row(id, Kind.TOGGLE, name, desc, kw);
        r.flag = flag;
        return r;
    }

    private static Row seg(String id, String name, String desc, String kw, StoredChoice choice, String... opts) {
        Row r = new Row(id, Kind.SEG, name, desc, kw);
        r.opts = opts;
        r.choice = choice;
        return r;
    }

    private static Row color(String id, String name, String desc, String kw, Stored<Integer> tint) {
        Row r = new Row(id, Kind.COLOR, name, desc, kw);
        r.tint = tint;
        return r;
    }

    private static Row slider(String id, String name, String desc, double min, double max, double step, int decimals,
                              String unit, Stored<Double> number) {
        Row r = new Row(id, Kind.SLIDER, name, desc, null);
        r.min = min;
        r.max = max;
        r.step = step;
        r.decimals = decimals;
        r.unit = unit;
        r.number = number;
        return r;
    }

    /** A slider whose last stop is a word, not a number. */
    private static Row lastStop(Row r, String text) {
        r.lastStop = text;
        return r;
    }

    private static Row dependsOn(Row r, String dep, String reason) {
        r.dep = dep;
        r.reason = reason;
        return r;
    }

    private static Module module(String id, String name, String desc, String kw, Stored<Boolean> flag, Row... rows) {
        Module m = new Module(id, name, desc, kw, rows);
        m.flag = flag;
        return m;
    }

    /**
     * The module-level form of {@link #background}: a leaf module whose toggle is HUD item {@code hudItem}'s
     * Background, for the items with no on/off of their own to host a sub-row (the scoreboard, tab list and chat;
     * a module's sub-rows are disabled while its toggle is off).
     */
    private static Module backgroundModule(String id, String name, String hudItem, String desc, String kw) {
        Module m = new Module(id, name, desc, kw);
        m.hudItem = hudItem;
        return m;
    }

    private static Category category(String id, String name, Module... modules) {
        return new Category(id, name, modules, new Section[0]);
    }

    private static Row inGame(String id, String desc, Stored<Boolean> flag) {
        return toggle(id, "In Game Only", desc, flag);
    }

    /**
     * A "Background" toggle row for HUD item {@code hudItem} (a {@code HudModules} id or one of
     * {@code HudBackground.OVERLAY_IDS}).
     */
    private static Row background(String id, String hudItem, String desc) {
        Row r = new Row(id, Kind.TOGGLE, "Background", desc, null);
        r.hudItem = hudItem;
        return r;
    }

    public static final List<Category> CATS;
    private static final Map<String, Row> ROWS = new LinkedHashMap<String, Row>();
    private static final Map<String, Module> MODULES = new LinkedHashMap<String, Module>();

    static {
        Row sessionKey = dependsOn(new Row("sessionKey", Kind.KEY, "Key", "The key you hold", null),
                "sessionHold", "Turn on Hold Key to Show");
        Row sessionReset = new Row("sessionReset", Kind.ACTION, "Reset Session",
                "Set session kills, finals, beds and wins to zero", null);
        sessionReset.label = "Reset";
        sessionReset.confirm = true;
        Row rewindOpenFolder = new Row("rewindOpenFolder", Kind.ACTION, "Open Folder", "Where your games are saved", "files");
        rewindOpenFolder.label = "Open";

        List<Category> cats = new ArrayList<Category>();
        cats.add(category("hud", "HUD",
                module("potion", "Potion", "Active effects and timers", "effects speed strength",
                        stored(c -> c.potionStatusEnabled, (c, v) -> c.potionStatusEnabled = v),
                        background("potionBg", "potion", "See-through panel behind it"),
                        inGame("potionInGame", "Hide it in lobbies",
                                stored(c -> c.potionInGameOnly, (c, v) -> c.potionInGameOnly = v))),
                module("armor", "Armor", "Equipped armor type", "durability",
                        stored(c -> c.armorTypeEnabled, (c, v) -> c.armorTypeEnabled = v),
                        background("armorBg", "armor", "See-through panel behind it"),
                        inGame("armorInGame", "Hide it in lobbies",
                                stored(c -> c.armorInGameOnly, (c, v) -> c.armorInGameOnly = v))),
                module("inventory", "Inventory", "Stored items at a glance", "items blocks",
                        stored(c -> c.inventoryHudEnabled, (c, v) -> c.inventoryHudEnabled = v),
                        background("inventoryBg", "inventory", "See-through panel behind it"),
                        inGame("inventoryInGame", "Hide it in lobbies",
                                stored(c -> c.inventoryInGameOnly, (c, v) -> c.inventoryInGameOnly = v))),
                module("genTimers", "Gen Timers", "Diamond and emerald timers", "generator diamond emerald",
                        stored(c -> c.genTimersEnabled, (c, v) -> c.genTimersEnabled = v),
                        background("genTimersBg", "diamondtimer", "See-through panels behind them"),
                        inGame("genTimersInGame", "Hide them in lobbies",
                                stored(c -> c.genTimersInGameOnly, (c, v) -> c.genTimersInGameOnly = v))),
                module("keystrokes", "Keystrokes", "WASD, mouse buttons, spacebar", "keys wasd clicks mouse",
                        stored(c -> c.keystrokesEnabled, (c, v) -> c.keystrokesEnabled = v),
                        background("keystrokesBg", "keystrokes", "See-through key caps"),
                        inGame("keystrokesInGame", "Hide it in lobbies",
                                stored(c -> c.keystrokesInGameOnly, (c, v) -> c.keystrokesInGameOnly = v))),
                module("fps", "FPS", "Frames per second", "frames performance",
                        stored(c -> c.fpsEnabled, (c, v) -> c.fpsEnabled = v),
                        background("fpsBg", "fps", "See-through box behind it"),
                        toggle("fpsBrackets", "Brackets", "Square brackets around the text",
                                stored(c -> c.fpsBrackets, (c, v) -> c.fpsBrackets = v)),
                        seg("fpsLabel", "Label", "FPS before or after the number, or no word", null,
                                stored(c -> TextModules.Label.of(c.fpsLabel).text,
                                        (c, i, o) -> c.fpsLabel = TextModules.Label.named(o).ordinal()),
                                "Before", "After", "Off")),
                module("cps", "CPS", "Clicks per second, left and right", "clicks",
                        stored(c -> c.cpsEnabled, (c, v) -> c.cpsEnabled = v),
                        background("cpsBg", "cps", "See-through box behind it"),
                        toggle("cpsBrackets", "Brackets", "Square brackets around the text",
                                stored(c -> c.cpsBrackets, (c, v) -> c.cpsBrackets = v)),
                        seg("cpsLabel", "Label", "CPS before or after the numbers, or no word", null,
                                stored(c -> TextModules.Label.of(c.cpsLabel).text,
                                        (c, i, o) -> c.cpsLabel = TextModules.Label.named(o).ordinal()),
                                "Before", "After", "Off")),
                module("ping", "Ping", "Your connection to the server", "latency ms",
                        stored(c -> c.pingEnabled, (c, v) -> c.pingEnabled = v),
                        background("pingBg", "ping", "See-through box behind it"),
                        toggle("pingBrackets", "Brackets", "Square brackets around the text",
                                stored(c -> c.pingBrackets, (c, v) -> c.pingBrackets = v)),
                        seg("pingLabel", "Label", "Ping before the number, ms after it, or no word", null,
                                stored(c -> TextModules.Label.of(c.pingLabel).text,
                                        (c, i, o) -> c.pingLabel = TextModules.Label.named(o).ordinal()),
                                "Before", "After", "Off"),
                        seg("pingUpdate", "Update", "How often it checks: every 10 s, or every 5 s", "refresh interval",
                                stored(c -> row("pingUpdate").options()
                                                [c.pingUpdate == ClientSettings.PING_UPDATE_FAST ? 1 : 0],
                                        (c, i, o) -> c.pingUpdate = i == 1 ? ClientSettings.PING_UPDATE_FAST
                                                : ClientSettings.PING_UPDATE_NORMAL),
                                "Normal", "Fast")),
                module("mapInfo", "Map Info", "Map name, build limit and blocks left", "height limit build",
                        stored(c -> c.heightLimitEnabled, (c, v) -> c.heightLimitEnabled = v),
                        background("mapInfoBg", "heightlimit", "See-through panel behind it"),
                        inGame("mapInfoInGame", "Hide it in lobbies",
                                stored(c -> c.heightLimitInGameOnly, (c, v) -> c.heightLimitInGameOnly = v))),
                module("teamUpgrades", "Team Upgrades", "Your team's upgrades and trap queue",
                        "traps forge sharpness protection heal pool",
                        stored(c -> c.teamUpgradesEnabled, (c, v) -> c.teamUpgradesEnabled = v),
                        background("teamUpgradesBg", "teamupgrades", "See-through panel behind it"),
                        seg("teamUpgradesLayout", "Layout", "Only what you own, or every upgrade", null,
                                stored(c -> row("teamUpgradesLayout").options()[clamp(c.teamUpgradesLayout, 0, 1)],
                                        (c, i, o) -> c.teamUpgradesLayout = i),
                                "Compact", "Full")),
                module("session", "Session Stats", "Kills, finals, beds and W/L", "kills finals beds wins stats",
                        stored(c -> c.sessionStatsEnabled, (c, v) -> c.sessionStatsEnabled = v),
                        background("sessionBg", "sessionstats", "See-through panel behind it"),
                        toggle("sessionHold", "Hold Key to Show", "Show the stats only while a key is held",
                                stored(c -> c.sessionStatsHoldKey, (c, v) -> c.sessionStatsHoldKey = v)),
                        sessionKey, sessionReset),
                module("spotify", "Spotify", "The song playing in the Spotify app", "music song media volume",
                        stored(c -> c.spotifyEnabled, (c, v) -> c.spotifyEnabled = v),
                        background("spotifyBg", "spotify", "See-through panel behind it"))));
        cats.add(category("combat", "Combat",
                module("handPos", "Hand Position", "Move and resize held item", "item sword viewmodel",
                        stored(c -> c.handPositionEnabled, (c, v) -> c.handPositionEnabled = v),
                        slider("handX", "X", "Left and right", -1, 1, 0.01, 2, "",
                                stored(c -> (double) c.handPosX, (c, v) -> c.handPosX = v.floatValue())),
                        slider("handY", "Y", "Up and down", -1, 1, 0.01, 2, "",
                                stored(c -> (double) c.handPosY, (c, v) -> c.handPosY = v.floatValue())),
                        slider("handZ", "Z", "Toward and away from you", -1, 1, 0.01, 2, "",
                                stored(c -> (double) c.handPosZ, (c, v) -> c.handPosZ = v.floatValue())),
                        slider("handScale", "Scale", "Size of the held item", 0.5, 2, 0.01, 2, "",
                                stored(c -> (double) c.handScale, (c, v) -> c.handScale = v.floatValue()))),
                module("tnt", "TNT Countdown", "Fuse timer for nearby TNT", "fuse explode",
                        stored(c -> c.tntFuseEnabled, (c, v) -> c.tntFuseEnabled = v),
                        seg("tntRadius", "Radius", "How far away TNT is tracked, in blocks", null,
                                stored(c -> String.valueOf(TNT_RADII[nearest(TNT_RADII, c.tntFuseRadius)]),
                                        (c, i, o) -> c.tntFuseRadius = TNT_RADII[i]),
                                "5", "10", "15", "20", "30")),
                module("noEsc", "Disable Esc Menu", "Stop Esc pausing the game", "pause escape",
                        stored(c -> c.suppressEscMenu, (c, v) -> c.suppressEscMenu = v)),
                module("zoom", "Zoom", "Zoom in while held; bind in Controls", "fov optifine magnify",
                        stored(c -> c.zoomEnabled, (c, v) -> c.zoomEnabled = v)),
                module("noHurtCam", "No Hurt Cam", "No screen tilt when you take damage", "damage shake tilt",
                        stored(c -> c.noHurtCam, (c, v) -> c.noHurtCam = v)),
                module("dynamicFov", "Dynamic FOV", "FOV changes when sprinting, with Speed and bows", "fov effects optifine static",
                        stored(c -> c.dynamicFov, (c, v) -> c.dynamicFov = v)),
                module("toggleSprint", "Toggle Sprint", "Press once to keep sprinting; bind in Controls", "auto sprint run",
                        stored(c -> c.toggleSprintEnabled, (c, v) -> c.toggleSprintEnabled = v)),
                module("clutch", "Practice", "Dummy and fireball drill in singleplayer",
                        "dummy knockback combo clutch void fireball pearl",
                        stored(c -> c.clutchPractice, (c, v) -> c.clutchPractice = v),
                        toggle("clutchBlocks", "Block Damage", "Fireballs break blocks; glass and end stone hold",
                                stored(c -> c.clutchBlockDamage, (c, v) -> c.clutchBlockDamage = v))),
                module("feedback", "Feedback", "A sound or flash when a technique lands",
                        "w tap wtap sprint reset combo hit marker sound technique",
                        stored(c -> c.feedback, (c, v) -> c.feedback = v),
                        toggle("fbWTap", "W Tap", "Let go of W after a hit, then hit again sprinting", "sprint reset",
                                stored(c -> c.fbWTap, (c, v) -> c.fbWTap = v)),
                        dependsOn(seg("fbWTapSound", "W Tap Sound", "Click one to hear it", "ding snap thump",
                                stored(c -> FeedbackRules.sounds()[FeedbackRules.cleanSound(c.fbWTapSound)],
                                        (c, i, o) -> c.fbWTapSound = i),
                                FeedbackRules.sounds()), "fbWTap", "Turn on W Tap"),
                        dependsOn(seg("fbWTapVisual", "W Tap Visual", "Click one to see it", "marker text glow combo arcade counter particles",
                                stored(c -> FeedbackRules.visuals()[FeedbackRules.cleanVisual(c.fbWTapVisual)],
                                        (c, i, o) -> c.fbWTapVisual = i),
                                FeedbackRules.visuals()), "fbWTap", "Turn on W Tap"))));
        cats.add(category("visuals", "Visuals",
                module("blockOverlay", "Block Overlay", "Highlight targeted block", "outline selection highlight",
                        stored(c -> c.blockOverlayEnabled, (c, v) -> c.blockOverlayEnabled = v),
                        inGame("boInGame", "Hide it in lobbies",
                                stored(c -> c.blockOverlayInGameOnly, (c, v) -> c.blockOverlayInGameOnly = v)),
                        toggle("boSee", "See-Through", "Show it through other blocks",
                                stored(c -> c.blockOverlaySeeThrough, (c, v) -> c.blockOverlaySeeThrough = v)),
                        seg("boStyle", "Style", "How the block is marked", null,
                                stored(c -> row("boStyle").options()[clamp(c.blockOverlayStyle, 0, 2)],
                                        (c, i, o) -> c.blockOverlayStyle = i),
                                "Outline", "Fill", "Both"),
                        slider("boOpacity", "Opacity", "How strong the highlight is", 5, 100, 5, 0, "%",
                                // the highlight's alpha as a percentage
                                stored(c -> (double) Math.round(((c.blockOverlayColor >>> 24) & 0xFF) * 100.0 / 255.0),
                                        (c, v) -> c.blockOverlayColor = (c.blockOverlayColor & 0x00FFFFFF)
                                                | ((int) Math.round(v * 255.0 / 100.0) << 24))),
                        color("boColor", "Color", "Colour of the highlight", "colour color hex",
                                stored(c -> c.blockOverlayColor & 0xFFFFFF,
                                        (c, rgb) -> c.blockOverlayColor = (c.blockOverlayColor & 0xFF000000)
                                                | (rgb & 0xFFFFFF)))),
                module("fullbright", "Fullbright", "See clearly in caves and at night; key in Controls",
                        "brightness gamma night vision light dark",
                        stored(c -> c.fullbright, (c, v) -> c.fullbright = v)),
                module("itemPhysics", "Item Physics", "Dropped items lie flat and tumble", "drops ground physic",
                        stored(c -> c.itemPhysics, (c, v) -> c.itemPhysics = v)),
                module("oldAnimations", "1.7 Animations", "Old sword, sneak and hit animations", "old animations legacy 1.7",
                        stored(c -> c.oldAnimations, (c, v) -> c.oldAnimations = v),
                        toggle("oaBlockHit", "Block Hit", "1.7 sword block, and swing while blocking", "blockhit sword",
                                stored(c -> c.oaBlockHit, (c, v) -> c.oaBlockHit = v)),
                        toggle("oaItemPosition", "Item Position", "Held items where 1.7 put them", "first person third person",
                                stored(c -> c.oaItemPosition, (c, v) -> c.oaItemPosition = v)),
                        toggle("oaSmoothSneak", "Smooth Sneak", "Camera glides down and up when you sneak", "crouch shift",
                                stored(c -> c.oaSmoothSneak, (c, v) -> c.oaSmoothSneak = v)),
                        toggle("oaHearts", "Hearts", "Hearts flash only when you take damage", "health blink",
                                stored(c -> c.oaHearts, (c, v) -> c.oaHearts = v)),
                        toggle("oaRedArmor", "Red Armor", "Armor turns red when a player is hit", "armour hurt",
                                stored(c -> c.oaRedArmor, (c, v) -> c.oaRedArmor = v))),
                module("particles", "Particles", "Crit, potion and block particle options", "effects sharpness",
                        stored(c -> c.particles, (c, v) -> c.particles = v),
                        toggle("ptAlwaysCrit", "Always Crit", "Crit and sharpness particles on every hit", "sharpness",
                                stored(c -> c.ptAlwaysCrit, (c, v) -> c.ptAlwaysCrit = v)),
                        toggle("ptHideOwnPotion", "Hide Own Potion", "No swirls from your own effects in first person", "effects swirls",
                                stored(c -> c.ptHideOwnPotion, (c, v) -> c.ptHideOwnPotion = v)),
                        toggle("ptHideBlockBreak", "Hide Block Break", "No pieces when blocks are hit or broken", "mining",
                                stored(c -> c.ptHideBlockBreak, (c, v) -> c.ptHideBlockBreak = v)),
                        seg("ptMultiplier", "Multiplier", "More crit and sharpness particles", "amount",
                                stored(c -> row("ptMultiplier").options()
                                                [ParticleRules.clampMultiplier(c.ptMultiplier) - 1],
                                        (c, i, o) -> c.ptMultiplier = ParticleRules.MIN_MULTIPLIER + i),
                                "1x", "2x", "3x")),
                module("motionBlur", "Motion Blur", "The world smears as you turn", "blur smooth polyblur camera",
                        stored(c -> c.motionBlur, (c, v) -> c.motionBlur = v),
                        slider("mbStrength", "Strength", "How far the smear reaches", 1, 9, 1, 0, "",
                                stored(c -> (double) MotionBlurRules.clampStrength(c.mbStrength),
                                        (c, v) -> c.mbStrength = MotionBlurRules.clampStrength((int) Math.round(v))))),
                module("ownNametag", "Own Nametag", "Your own name tag in third person", "name tag f5 self third person",
                        stored(c -> c.ownNametag, (c, v) -> c.ownNametag = v)),
                module("tabHF", "Hide Tab Header/Footer", "Hide tab header and footer", "tab list",
                        stored(c -> c.tabHideHeaderFooter, (c, v) -> c.tabHideHeaderFooter = v)),
                backgroundModule("scoreboardBg", "Scoreboard Background", "scoreboard",
                        "See-through fill behind the sidebar", "transparent opacity box"),
                backgroundModule("tabListBg", "Tab List Background", "tablist",
                        "See-through fills behind the player list", "transparent opacity box")));
        cats.add(category("chat", "Chat",
                module("chatStack", "Stack Spam Messages", "Collapse repeats into one (xN) line", "spam repeat compact",
                        stored(c -> c.chatStackSpam, (c, v) -> c.chatStackSpam = v),
                        toggle("stackBlanks", "Ignore Blank Lines", "Never stack empty lines",
                                stored(c -> c.chatStackIgnoreBlanks, (c, v) -> c.chatStackIgnoreBlanks = v)),
                        toggle("stackTime", "Time-Based Stacking", "Only stack repeats that arrive close together",
                                stored(c -> c.chatStackTimeBased, (c, v) -> c.chatStackTimeBased = v)),
                        dependsOn(slider("stackWindow", "Timeframe", "How close together, in seconds", 1, 30, 1, 0, "s",
                                        stored(c -> (double) c.chatStackWindowSec,
                                                (c, v) -> c.chatStackWindowSec = v.floatValue())),
                                "stackTime", "Turn on Time-Based Stacking")),
                module("chatNotify", "Chat Notifications", "Sound alerts from chat lines", "sound alert ping",
                        stored(c -> c.chatNotifications, (c, v) -> c.chatNotifications = v),
                        toggle("notifyMention", "Mention Sound", "Play a sound when someone says your name", "sound ping",
                                stored(c -> c.chatNotifyMention, (c, v) -> c.chatNotifyMention = v)),
                        toggle("notifyInc", "Inc Alert", "Play a sound when a teammate calls INC", "sound incoming",
                                stored(c -> c.chatNotifyInc, (c, v) -> c.chatNotifyInc = v)),
                        toggle("notifyBed", "Bed Alert", "Play a sound when a teammate calls bed", "sound ping",
                                stored(c -> c.chatNotifyBed, (c, v) -> c.chatNotifyBed = v)),
                        toggle("notifyBg", "BG Alert", "Play a sound when a teammate calls bg", "sound ping",
                                stored(c -> c.chatNotifyBg, (c, v) -> c.chatNotifyBg = v))),
                module("chatUnlimited", "Unlimited Chat", "Raise message history to 32k lines", "history lines scroll",
                        stored(c -> c.chatUnlimited, (c, v) -> c.chatUnlimited = v)),
                module("chatKeep", "Keep Chat History", "Keep chat across server switches", "history",
                        stored(c -> c.chatKeepHistory, (c, v) -> c.chatKeepHistory = v)),
                module("chatCopy", "Copy Chat", "Right-click a message to copy it", "clipboard",
                        stored(c -> c.chatCopy, (c, v) -> c.chatCopy = v)),
                module("chatLong", "Longer Messages", "256-character chat on Hypixel", "length limit",
                        stored(c -> c.chatLongMessages, (c, v) -> c.chatLongMessages = v)),
                backgroundModule("chatBg", "Chat Background", "chat", "Fill behind chat lines", "transparent opacity box"),
                module("incKey", "Send INC Keybind", "Sends /pc INC; bind in Controls", "incoming party",
                        stored(c -> c.pcIncKey, (c, v) -> c.pcIncKey = v)),
                // /cp and /cg over Cobblify's own relay, never through Hypixel.
                module("cobblifyChat", "Cobblify Chat", "Chat with other Cobblify players", "relay cp cg",
                        // On while either channel is (both off: no connection).
                        stored(c -> c.chatParty || c.chatGlobal, (c, v) -> {
                            if (!v) {
                                c.chatParty = false;
                                c.chatGlobal = false;
                            } else if (!c.chatParty && !c.chatGlobal) {
                                c.chatParty = true; // Global stays opt-in
                            }
                        }),
                        toggle("chatParty", "Party Chat", "/cp to partymates who use Cobblify", "party cp",
                                stored(c -> c.chatParty, (c, v) -> c.chatParty = v)),
                        toggle("chatGlobal", "Global Chat", "/cg to every Cobblify player with it on",
                                "global cg everyone", stored(c -> c.chatGlobal, (c, v) -> c.chatGlobal = v)))));
        cats.add(category("hypixel", "Hypixel",
                module("stats", "Hypixel Stats", "Player stats on screen", "fkdr stars level wlr duels division",
                        stored(c -> c.playerStats, (c, v) -> c.playerStats = v),
                        toggle("statsNametag", "Show Nametag", "Above players' heads",
                                stored(c -> c.playerStatsNametag, (c, v) -> c.playerStatsNametag = v)),
                        toggle("statsTab", "Show Tab", "Next to names in the tab list",
                                stored(c -> c.playerStatsTab, (c, v) -> c.playerStatsTab = v)),
                        toggle("statsHover", "Chat Hover", "When you hover a name in chat",
                                stored(c -> c.playerStatsChatHover, (c, v) -> c.playerStatsChatHover = v)),
                        toggle("statsChat", "Chat Stats", "Posted in chat when players join",
                                stored(c -> c.playerStatsChat, (c, v) -> c.playerStatsChat = v)),
                        toggle("statsRank", "Show Rank", "Include each player's rank",
                                stored(c -> c.playerStatsShowRank, (c, v) -> c.playerStatsShowRank = v)),
                        toggle("statsReport", "Party Report", "Your party's stats when you queue",
                                stored(c -> c.statsSweatReport, (c, v) -> c.statsSweatReport = v))),
                module("nickUtils", "Nick Utils", "Detect and denick nicked players", "nick denick",
                        stored(c -> c.nickUtils, (c, v) -> c.nickUtils = v),
                        toggle("nickNotify", "Nick Notify", "Tell you when a nicked player is found",
                                stored(c -> c.nickNotify, (c, v) -> c.nickNotify = v)),
                        toggle("autoDenick", "Auto Denick", "Look up nicked players' real names",
                                stored(c -> c.autoDenick, (c, v) -> c.autoDenick = v))),
                module("tagUtils", "Tag Utils", "Urchin cheater tags", "cheater hacker blacklist",
                        stored(c -> c.tagUtils, (c, v) -> c.tagUtils = v),
                        toggle("tagUrchin", "Urchin", "Tags from the Urchin list",
                                stored(c -> c.urchinTags, (c, v) -> c.urchinTags = v)),
                        toggle("tagTab", "Tab Badge", "Next to names in the tab list",
                                stored(c -> c.tagBadgeTab, (c, v) -> c.tagBadgeTab = v)),
                        toggle("tagNametag", "Nametag Badge", "Above players' heads",
                                stored(c -> c.tagBadgeNametag, (c, v) -> c.tagBadgeNametag = v)),
                        toggle("tagChat", "Chat Alert", "A chat line when a tagged player joins",
                                stored(c -> c.tagChatAlert, (c, v) -> c.tagChatAlert = v)),
                        toggle("tagSound", "Alert Sound", "Play a sound with the chat alert", "sound",
                                stored(c -> c.tagAlertSound, (c, v) -> c.tagAlertSound = v))),
                module("autoGg", "Auto GG", "Say gg when a game ends", "gg",
                        stored(c -> c.autoGg, (c, v) -> c.autoGg = v)),
                module("partyJoin", "Party Join Alert", "Warns when a party queues", "queue",
                        stored(c -> c.partyJoinAlert, (c, v) -> c.partyJoinAlert = v)),
                module("split", "Split", "SPLIT over your forge when a teammate dies", "forge generator teammate death respawn",
                        stored(c -> c.splitEnabled, (c, v) -> c.splitEnabled = v),
                        toggle("splitInbound", "Teammate Returning", "CHECK when a teammate comes back to base toward the forge",
                                "inbound behind arrive", stored(c -> c.splitInbound, (c, v) -> c.splitInbound = v))),
                module("rewind", "Rewind", "Records your games", "replay recording",
                        stored(c -> c.rewind, (c, v) -> c.rewind = v),
                        toggle("rewindRecord", "Record Games", "Save every game you play", "record",
                                stored(c -> c.rewindRecordGames, (c, v) -> c.rewindRecordGames = v)),
                        lastStop(slider("rewindGamesKept", "Games Kept", "Older games are deleted, starred ones stay",
                                        GamesKept.MIN, GamesKept.UNLIMITED, GamesKept.STEP, 0, "",
                                        stored(c -> (double) GamesKept.clean(c.rewindGamesKept),
                                                (c, v) -> c.rewindGamesKept = GamesKept.clean((int) Math.round(v)))),
                                "Unlimited"),
                        new Row("rewindMarkerKey", Kind.KEY, "Marker Key", "Mark a moment in the game", "bookmark"),
                        new Row("rewindCleanKey", Kind.KEY, "Clean View Key", "Hide the HUD while watching", null),
                        rewindOpenFolder)));
        // The Settings page is one headerless section: the HUD size, then this menu's size, font and accent.
        cats.add(new Category("settings", "Settings", new Module[0], new Section[]{
                new Section(null,
                        seg("hudSize", "HUD Size", "Size of every HUD module", "scale",
                                stored(c -> SIZES[clamp(c.defaultTextSize, 0, 2)], (c, i, o) -> c.setHudSize(i)),
                                "Small", "Medium", "Large"),
                        seg("guiSize", "GUI Size", "Size of this menu", "menu scale",
                                stored(c -> SIZES[clamp(c.guiSize, 0, 2)], (c, i, o) -> c.guiSize = i),
                                "Small", "Medium", "Large"),
                        seg("font", "Font", "Text in this menu and the HUD", "minecraft typeface text",
                                stored(c -> c.minecraftFont() ? "Minecraft" : "Modern",
                                        (c, i, o) -> c.guiFont = "Minecraft".equals(o) ? GuiTheme.FONT_MINECRAFT
                                                : GuiTheme.FONT_MODERN),
                                "Minecraft", "Modern"),
                        color("accent", "Accent", "Colour for on and selected", "colour color theme highlight hex",
                                stored(c -> GuiTheme.color(c.guiAccent) & 0xFFFFFF,
                                        (c, rgb) -> c.guiAccent = GuiTheme.hexToken(rgb))))}));
        CATS = Collections.unmodifiableList(cats);
        for (Category c : CATS) {
            for (Module m : c.modules) {
                MODULES.put(m.id, m);
                for (Row r : m.rows) ROWS.put(r.id, r);
            }
            for (Section s : c.sections) for (Row r : s.rows) ROWS.put(r.id, r);
        }
    }

    private static int nearest(int[] values, int v) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
        }
        return best;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(hi, v);
    }

    public static Row row(String id) {
        return ROWS.get(id);
    }

    /** The HUD item Background row or module {@code id} switches, or null if it is neither. */
    public static String hudItem(String id) {
        Row r = ROWS.get(id);
        if (r != null) return r.hudItem;
        Module m = MODULES.get(id);
        return m == null ? null : m.hudItem;
    }

    /** Where toggle row or module switch {@code id} keeps its value; null for a Background one or any other id. */
    public static Stored<Boolean> flag(String id) {
        Row r = ROWS.get(id);
        if (r != null) return r.flag;
        Module m = MODULES.get(id);
        return m == null ? null : m.flag;
    }

    public static Module module(String id) {
        return MODULES.get(id);
    }

    public static Category category(String id) {
        for (Category c : CATS) if (c.id.equals(id)) return c;
        return null;
    }
}
