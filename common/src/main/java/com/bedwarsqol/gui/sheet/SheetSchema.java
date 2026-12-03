package com.bedwarsqol.gui.sheet;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the settings sheet lists: categories, modules, their rows and the Settings page sections, in the
 * approved prototype's order and copy ({@code CATS} in its {@code app.js}). A tree shows only the modules and rows
 * its {@link SheetValues} has, so Lunar's shorter list comes from the same table. Platform-only modules (Zoom and No
 * Hurt Cam, Ornithe) also need the tree to opt in ({@link SheetValues#hasPlatformOnly}); see {@link #shows}.
 */
public final class SheetSchema {

    private SheetSchema() {
    }

    public enum Kind { TOGGLE, SEG, COLOR, SLIDER, KEY, ACTION }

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
        String dep, reason, label;
        boolean confirm;
        /** The HUD item a Background row switches; null for every other row. */
        String hudItem;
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
        /** Row id this row depends on (it is disabled while that toggle is off), or null. */
        public String dep() { return dep; }
        public String reason() { return reason; }
        /** Button text of an action row. */
        public String label() { return label; }
        /** An action that asks for a second press. */
        public boolean confirm() { return confirm; }
        /** The HUD item id this Background row switches, or null if it is not a Background row. */
        public String hudItem() { return hudItem; }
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

    private static Row toggle(String id, String name, String desc) {
        return new Row(id, Kind.TOGGLE, name, desc, null);
    }

    private static Row toggle(String id, String name, String desc, String kw) {
        return new Row(id, Kind.TOGGLE, name, desc, kw);
    }

    private static Row seg(String id, String name, String desc, String kw, String... opts) {
        Row r = new Row(id, Kind.SEG, name, desc, kw);
        r.opts = opts;
        return r;
    }

    private static Row color(String id, String name, String desc, String kw) {
        return new Row(id, Kind.COLOR, name, desc, kw);
    }

    private static Row slider(String id, String name, String desc, double min, double max, double step, int decimals, String unit) {
        Row r = new Row(id, Kind.SLIDER, name, desc, null);
        r.min = min;
        r.max = max;
        r.step = step;
        r.decimals = decimals;
        r.unit = unit;
        return r;
    }

    private static Row dependsOn(Row r, String dep, String reason) {
        r.dep = dep;
        r.reason = reason;
        return r;
    }

    private static Module module(String id, String name, String desc, String kw, Row... rows) {
        return new Module(id, name, desc, kw, rows);
    }

    /**
     * The module-level form of {@link #background}: a leaf module whose toggle is HUD item {@code hudItem}'s
     * Background, for the items with no on/off of their own to host a sub-row (the scoreboard, tab list and chat;
     * a module's sub-rows are disabled while its toggle is off). Platform-only like the rows ({@link #platformOnly}).
     */
    private static Module backgroundModule(String id, String name, String hudItem, String desc, String kw) {
        Module m = new Module(id, name, desc, kw);
        m.hudItem = hudItem;
        return m;
    }

    private static Category category(String id, String name, Module... modules) {
        return new Category(id, name, modules, new Section[0]);
    }

    private static Row inGame(String id, String desc) {
        return toggle(id, "In Game Only", desc);
    }

    /**
     * A "Background" toggle row for HUD item {@code hudItem} (a {@code HudModules} id or one of
     * {@code HudBackground.OVERLAY_IDS}). It is platform-only (see {@link #platformOnly}): Forge's {@code has}
     * accepts every schema id, so a shared module's Background row would otherwise appear there.
     */
    private static Row background(String id, String hudItem, String desc) {
        Row r = toggle(id, "Background", desc);
        r.hudItem = hudItem;
        return r;
    }

    public static final List<Category> CATS;
    private static final Map<String, Row> ROWS = new LinkedHashMap<String, Row>();
    private static final Map<String, Module> MODULES = new LinkedHashMap<String, Module>();
    /**
     * Modules only some platforms have: a tree whose {@link SheetValues#has} accepts every schema id (Forge's does)
     * still lists these only if it opts in. Zoom, No Hurt Cam, Dynamic FOV, Toggle Sprint, Team Upgrades, the FPS,
     * CPS and Ping HUD modules, the Fullbright, Item Physics, 1.7 Animations, Particles, Motion Blur and Own
     * Nametag Visuals modules, Rewind and Cobblify Chat are the Ornithe build's; Lunar has its own.
     */
    private static final Set<String> PLATFORM_ONLY = new HashSet<String>(Arrays.asList("zoom", "noHurtCam", "toggleSprint", "dynamicFov",
            "teamUpgrades", "fps", "cps", "ping", "fullbright", "itemPhysics", "oldAnimations", "particles",
            "motionBlur", "ownNametag", "rewind", "cobblifyChat"));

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
                        background("potionBg", "potion", "See-through panel behind it"),
                        inGame("potionInGame", "Hide it in lobbies")),
                module("armor", "Armor", "Equipped armor type", "durability",
                        background("armorBg", "armor", "See-through panel behind it"),
                        inGame("armorInGame", "Hide it in lobbies")),
                module("inventory", "Inventory", "Stored items at a glance", "items blocks",
                        background("inventoryBg", "inventory", "See-through panel behind it"),
                        inGame("inventoryInGame", "Hide it in lobbies")),
                module("genTimers", "Gen Timers", "Diamond and emerald timers", "generator diamond emerald",
                        background("genTimersBg", "diamondtimer", "See-through panels behind them"),
                        inGame("genTimersInGame", "Hide them in lobbies")),
                module("keystrokes", "Keystrokes", "WASD, mouse buttons, spacebar", "keys wasd clicks mouse",
                        background("keystrokesBg", "keystrokes", "See-through key caps"),
                        inGame("keystrokesInGame", "Hide it in lobbies")),
                module("fps", "FPS", "Frames per second", "frames performance",
                        background("fpsBg", "fps", "See-through box behind it"),
                        toggle("fpsBrackets", "Brackets", "Square brackets around the text"),
                        seg("fpsLabel", "Label", "FPS before or after the number, or no word", null, "Before", "After", "Off")),
                module("cps", "CPS", "Clicks per second, left and right", "clicks",
                        background("cpsBg", "cps", "See-through box behind it"),
                        toggle("cpsBrackets", "Brackets", "Square brackets around the text"),
                        seg("cpsLabel", "Label", "CPS before or after the numbers, or no word", null, "Before", "After", "Off")),
                module("ping", "Ping", "Your connection to the server", "latency ms",
                        background("pingBg", "ping", "See-through box behind it"),
                        toggle("pingBrackets", "Brackets", "Square brackets around the text"),
                        seg("pingLabel", "Label", "Ping before the number, ms after it, or no word", null, "Before", "After", "Off")),
                module("mapInfo", "Map Info", "Map name, build limit and blocks left", "height limit build",
                        background("mapInfoBg", "heightlimit", "See-through panel behind it"),
                        inGame("mapInfoInGame", "Hide it in lobbies")),
                module("teamUpgrades", "Team Upgrades", "Your team's upgrades and trap queue",
                        "traps forge sharpness protection heal pool",
                        background("teamUpgradesBg", "teamupgrades", "See-through panel behind it"),
                        seg("teamUpgradesLayout", "Layout", "Only what you own, or every upgrade", null, "Compact", "Full")),
                module("session", "Session Stats", "Kills, finals, beds and W/L", "kills finals beds wins stats",
                        background("sessionBg", "sessionstats", "See-through panel behind it"),
                        toggle("sessionHold", "Hold Key to Show", "Show the stats only while a key is held"),
                        sessionKey, sessionReset)));
        cats.add(category("combat", "Combat",
                module("handPos", "Hand Position", "Move and resize held item", "item sword viewmodel",
                        slider("handX", "X", "Left and right", -1, 1, 0.01, 2, ""),
                        slider("handY", "Y", "Up and down", -1, 1, 0.01, 2, ""),
                        slider("handZ", "Z", "Toward and away from you", -1, 1, 0.01, 2, ""),
                        slider("handScale", "Scale", "Size of the held item", 0.5, 2, 0.01, 2, "")),
                module("tnt", "TNT Countdown", "Fuse timer for nearby TNT", "fuse explode",
                        seg("tntRadius", "Radius", "How far away TNT is tracked, in blocks", null, "5", "10", "15", "20", "30")),
                module("noEsc", "Disable Esc Menu", "Stop Esc pausing the game", "pause escape"),
                module("zoom", "Zoom", "Zoom in while held; bind in Controls", "fov optifine magnify"),
                module("noHurtCam", "No Hurt Cam", "No screen tilt when you take damage", "damage shake tilt"),
                module("dynamicFov", "Dynamic FOV", "FOV changes when sprinting, with Speed and bows", "fov effects optifine static"),
                module("toggleSprint", "Toggle Sprint", "Press once to keep sprinting; bind in Controls", "auto sprint run"),
                module("clutch", "Clutch Practice", "Pearl and fireball drill in singleplayer", "void fireball pearl",
                        toggle("clutchBlocks", "Block Damage", "Fireballs break blocks; glass and end stone hold"))));
        cats.add(category("visuals", "Visuals",
                module("blockOverlay", "Block Overlay", "Highlight targeted block", "outline selection highlight",
                        inGame("boInGame", "Hide it in lobbies"),
                        toggle("boSee", "See-Through", "Show it through other blocks"),
                        seg("boStyle", "Style", "How the block is marked", null, "Outline", "Fill", "Both"),
                        slider("boOpacity", "Opacity", "How strong the highlight is", 5, 100, 5, 0, "%"),
                        color("boColor", "Color", "Colour of the highlight", "colour color hex")),
                module("fullbright", "Fullbright", "See clearly in caves and at night; key in Controls",
                        "brightness gamma night vision light dark"),
                module("itemPhysics", "Item Physics", "Dropped items lie flat and tumble", "drops ground physic"),
                module("oldAnimations", "1.7 Animations", "Old sword, sneak and hit animations", "old animations legacy 1.7",
                        toggle("oaBlockHit", "Block Hit", "1.7 sword block, and swing while blocking", "blockhit sword"),
                        toggle("oaItemPosition", "Item Position", "Held items where 1.7 put them", "first person third person"),
                        toggle("oaSmoothSneak", "Smooth Sneak", "Camera glides down and up when you sneak", "crouch shift"),
                        toggle("oaHearts", "Hearts", "Hearts flash only when you take damage", "health blink"),
                        toggle("oaRedArmor", "Red Armor", "Armor turns red when a player is hit", "armour hurt")),
                module("particles", "Particles", "Crit, potion and block particle options", "effects sharpness",
                        toggle("ptAlwaysCrit", "Always Crit", "Crit and sharpness particles on every hit", "sharpness"),
                        toggle("ptHideOwnPotion", "Hide Own Potion", "No swirls from your own effects in first person", "effects swirls"),
                        toggle("ptHideBlockBreak", "Hide Block Break", "No pieces when blocks are hit or broken", "mining"),
                        seg("ptMultiplier", "Multiplier", "More crit and sharpness particles", "amount", "1x", "2x", "3x")),
                module("motionBlur", "Motion Blur", "The world smears as you turn", "blur smooth polyblur camera",
                        slider("mbStrength", "Strength", "How far the smear reaches", 1, 9, 1, 0, "")),
                module("ownNametag", "Own Nametag", "Your own name tag in third person", "name tag f5 self third person"),
                module("tabHF", "Hide Tab Header/Footer", "Hide tab header and footer", "tab list"),
                backgroundModule("scoreboardBg", "Scoreboard Background", "scoreboard",
                        "See-through fill behind the sidebar", "transparent opacity box"),
                backgroundModule("tabListBg", "Tab List Background", "tablist",
                        "See-through fills behind the player list", "transparent opacity box")));
        cats.add(category("chat", "Chat",
                module("chatStack", "Stack Spam Messages", "Collapse repeats into one (xN) line", "spam repeat compact",
                        toggle("stackBlanks", "Ignore Blank Lines", "Never stack empty lines"),
                        toggle("stackTime", "Time-Based Stacking", "Only stack repeats that arrive close together"),
                        dependsOn(slider("stackWindow", "Timeframe", "How close together, in seconds", 1, 30, 1, 0, "s"),
                                "stackTime", "Turn on Time-Based Stacking")),
                module("chatNotify", "Chat Notifications", "Sound alerts from chat lines", "sound alert ping",
                        toggle("notifyMention", "Mention Sound", "Play a sound when someone says your name", "sound ping"),
                        toggle("notifyInc", "Inc Alert", "Play a sound when a teammate calls INC", "sound incoming"),
                        toggle("notifyBed", "Bed Alert", "Play a sound when a teammate calls bed", "sound ping"),
                        toggle("notifyBg", "BG Alert", "Play a sound when a teammate calls bg", "sound ping")),
                module("chatUnlimited", "Unlimited Chat", "Raise message history to 32k lines", "history lines scroll"),
                module("chatKeep", "Keep Chat History", "Keep chat across server switches", "history"),
                module("chatCopy", "Copy Chat", "Right-click a message to copy it", "clipboard"),
                module("chatLong", "Longer Messages", "256-character chat on Hypixel", "length limit"),
                backgroundModule("chatBg", "Chat Background", "chat", "Fill behind chat lines", "transparent opacity box"),
                // Lunar has no Chat Notifications module, so there Inc, Bed and BG Alert are modules of their own.
                module("incAlert", "Inc Alert", "Sound when a teammate says inc", "sound incoming"),
                module("bedAlert", "Bed Alert", "Sound when a teammate says bed", "sound ping"),
                module("bgAlert", "BG Alert", "Sound when a teammate says bg", "sound ping"),
                module("incKey", "Send INC Keybind", "Sends /pc INC; bind in Controls", "incoming party"),
                // Ornithe only: /cp and /cg over Cobblify's own relay, never through Hypixel.
                module("cobblifyChat", "Cobblify Chat", "Chat with other Cobblify players", "relay cp cg",
                        toggle("chatParty", "Party Chat", "/cp to partymates who use Cobblify", "party cp"),
                        toggle("chatGlobal", "Global Chat", "/cg to every Cobblify player with it on",
                                "global cg everyone"))));
        cats.add(category("hypixel", "Hypixel",
                module("stats", "Hypixel Stats", "BedWars stats on screen", "fkdr stars level wlr",
                        toggle("statsNametag", "Show Nametag", "Above players' heads"),
                        toggle("statsTab", "Show Tab", "Next to names in the tab list"),
                        toggle("statsHover", "Chat Hover", "When you hover a name in chat"),
                        toggle("statsChat", "Chat Stats", "Posted in chat when players join"),
                        toggle("statsRank", "Show Rank", "Include each player's rank"),
                        toggle("statsReport", "Party Report", "Your party's stats when you queue")),
                module("nickUtils", "Nick Utils", "Detect and denick nicked players", "nick denick",
                        toggle("nickNotify", "Nick Notify", "Tell you when a nicked player is found"),
                        toggle("autoDenick", "Auto Denick", "Look up nicked players' real names")),
                module("tagUtils", "Tag Utils", "Urchin cheater tags", "cheater hacker blacklist",
                        toggle("tagUrchin", "Urchin", "Tags from the Urchin list"),
                        toggle("tagTab", "Tab Badge", "Next to names in the tab list"),
                        toggle("tagNametag", "Nametag Badge", "Above players' heads"),
                        toggle("tagChat", "Chat Alert", "A chat line when a tagged player joins"),
                        toggle("tagSound", "Alert Sound", "Play a sound with the chat alert", "sound")),
                module("autoGg", "Auto GG", "Say gg when a game ends", "gg"),
                module("partyJoin", "Party Join Alert", "Warns when a party queues", "queue"),
                module("split", "Split", "SPLIT over your forge when a teammate dies", "forge generator teammate death respawn",
                        toggle("splitHud", "Crosshair Cue", "Also above your crosshair right after you respawn", "hud respawn"),
                        toggle("splitInbound", "Teammate Returning", "CHECK when a teammate comes back to base toward the forge",
                                "inbound behind arrive")),
                module("rewind", "Rewind", "Records your games", "replay recording",
                        toggle("rewindRecord", "Record Games", "Save every game you play", "record"),
                        new Row("rewindMarkerKey", Kind.KEY, "Marker Key", "Mark a moment in the game", "bookmark"),
                        new Row("rewindCleanKey", Kind.KEY, "Clean View Key", "Hide the HUD while watching", null),
                        rewindOpenFolder)));
        // The Settings page is one headerless section: the HUD sizes, then this menu's size and accent.
        cats.add(new Category("settings", "Settings", new Module[0], new Section[]{
                new Section(null,
                        seg("hudSize", "HUD Size", "Size of every HUD module", "scale", "Small", "Medium", "Large"),
                        seg("sbSize", "Scoreboard Size", "Size of the sidebar scoreboard", "sidebar", "Small", "Medium", "Large"),
                        seg("tabSize", "Tab List Size", "Size of the player list", "players", "Small", "Medium", "Large"),
                        seg("guiSize", "GUI Size", "Size of this menu", "menu scale", "Small", "Medium", "Large"),
                        seg("font", "Font", "Text in this menu and the HUD", "minecraft typeface text", "Minecraft", "Modern"),
                        color("accent", "Accent", "Colour for on and selected", "colour color theme highlight hex"))}));
        CATS = Collections.unmodifiableList(cats);
        for (Category c : CATS) {
            for (Module m : c.modules) {
                MODULES.put(m.id, m);
                for (Row r : m.rows) ROWS.put(r.id, r);
            }
            for (Section s : c.sections) for (Row r : s.rows) ROWS.put(r.id, r);
        }
    }

    public static Row row(String id) {
        return ROWS.get(id);
    }

    /**
     * Whether {@code id} is a platform-only module, a row of one, a Background row (see {@link #background}) or a
     * Background module (see {@link #backgroundModule}).
     */
    public static boolean platformOnly(String id) {
        Row r = ROWS.get(id);
        if (r != null && r.hudItem != null) return true;
        Module m = r != null ? r.module : MODULES.get(id);
        return m != null && (PLATFORM_ONLY.contains(m.id) || m.hudItem != null);
    }

    /** The HUD item Background row or module {@code id} switches, or null if it is neither. */
    public static String hudItem(String id) {
        Row r = ROWS.get(id);
        if (r != null) return r.hudItem;
        Module m = MODULES.get(id);
        return m == null ? null : m.hudItem;
    }

    /** Whether the sheet lists module or row {@code id} on the platform behind {@code values}. */
    public static boolean shows(SheetValues values, String id) {
        return values.has(id) && (!platformOnly(id) || values.hasPlatformOnly(id));
    }

    public static Module module(String id) {
        return MODULES.get(id);
    }

    public static Category category(String id) {
        for (Category c : CATS) if (c.id.equals(id)) return c;
        return null;
    }
}
