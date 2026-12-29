package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.CombatFeedback;
import com.bedwarsqol.feature.MotionBlur;
import com.bedwarsqol.feature.SessionHoldKey;
import com.bedwarsqol.feature.SessionStatsWatch;
import com.bedwarsqol.gui.sheet.SheetSchema;
import com.bedwarsqol.gui.sheet.SheetValues;
import com.bedwarsqol.gui.sheet.SheetLayout;
import com.bedwarsqol.hud.BedwarsHudRenderer;
import com.bedwarsqol.hud.HudModuleState;
import com.bedwarsqol.hud.HudModules;
import com.bedwarsqol.rewind.RewindDir;
import com.bedwarsqol.stats.StatsCache;
import net.minecraft.client.Minecraft;
import org.lwjgl.input.Keyboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The settings sheet's rows, read from and written to {@link ClientSettings}. Every write saves. It has every module
 * and row in {@link SheetSchema}, and the footer's Reset Positions; the per-item Background rows read and write their
 * HUD item ({@link SheetSchema#hudItem}) through {@link HudModules}.
 */
final class SettingsBindings implements SheetValues {

    static ClientSettings settings() {
        if (BedwarsQol.config == null) {
            // Sanitized, so the one-time migrations stamp it now and cannot undo a later toggle on save.
            BedwarsQol.config = new ClientSettings();
            BedwarsQol.config.sanitize();
        }
        return BedwarsQol.config;
    }

    /** The key that opens and closes the sheet: the vanilla keybinding, rebindable in Controls. */
    static int settingsKey() {
        return BedwarsQol.settingsKeyBinding == null ? Keyboard.KEY_RSHIFT : BedwarsQol.settingsKeyBinding.getKeyCode();
    }

    /** The sheet module for an Edit HUD module, or null. */
    static String moduleForHud(String hudId) {
        if (BedwarsHudRenderer.POTION_HUD.equals(hudId)) return "potion";
        if (BedwarsHudRenderer.ARMOR_HUD.equals(hudId)) return "armor";
        if (BedwarsHudRenderer.KEYSTROKES_HUD.equals(hudId)) return "keystrokes";
        if (BedwarsHudRenderer.INVENTORY_HUD.equals(hudId)) return "inventory";
        if (BedwarsHudRenderer.DIAMOND_TIMER_HUD.equals(hudId) || BedwarsHudRenderer.EMERALD_TIMER_HUD.equals(hudId)) {
            return "genTimers";
        }
        if (BedwarsHudRenderer.SESSION_HUD.equals(hudId)) return "session";
        if (BedwarsHudRenderer.HEIGHT_LIMIT_HUD.equals(hudId)) return "mapInfo";
        if (BedwarsHudRenderer.TEAM_UPGRADES_HUD.equals(hudId)) return "teamUpgrades";
        if (BedwarsHudRenderer.SPOTIFY_HUD.equals(hudId)) return "spotify";
        if (BedwarsHudRenderer.FPS_HUD.equals(hudId)) return "fps";
        if (BedwarsHudRenderer.CPS_HUD.equals(hudId)) return "cps";
        if (BedwarsHudRenderer.PING_HUD.equals(hudId)) return "ping";
        // the overlays' sheet module is their Background switch (they have no on/off of their own)
        if (BedwarsHudRenderer.SCOREBOARD_HUD.equals(hudId)) return "scoreboardBg";
        if (BedwarsHudRenderer.TAB_LIST_HUD.equals(hudId)) return "tabListBg";
        if (BedwarsHudRenderer.CHAT_HUD.equals(hudId)) return "chatBg";
        return null;
    }

    /**
     * The HUD items a sheet switch shows when it goes from off to on, so they take their first free Auto spot: only the
     * module enable switches, listed here on purpose (not derived from {@link #moduleForHud}). A Background switch, In
     * Game Only, any other row and the scoreboard, chat and tab list show nothing, so they never move an item.
     */
    static List<String> hudIdsShownBy(String rowId) {
        List<String> ids;
        switch (rowId == null ? "" : rowId) {
            case "potion": ids = Collections.singletonList(BedwarsHudRenderer.POTION_HUD); break;
            case "armor": ids = Collections.singletonList(BedwarsHudRenderer.ARMOR_HUD); break;
            case "inventory": ids = Collections.singletonList(BedwarsHudRenderer.INVENTORY_HUD); break;
            case "genTimers":
                ids = Arrays.asList(BedwarsHudRenderer.DIAMOND_TIMER_HUD, BedwarsHudRenderer.EMERALD_TIMER_HUD);
                break;
            case "keystrokes": ids = Collections.singletonList(BedwarsHudRenderer.KEYSTROKES_HUD); break;
            case "mapInfo": ids = Collections.singletonList(BedwarsHudRenderer.HEIGHT_LIMIT_HUD); break;
            case "session": ids = Collections.singletonList(BedwarsHudRenderer.SESSION_HUD); break;
            case "teamUpgrades": ids = Collections.singletonList(BedwarsHudRenderer.TEAM_UPGRADES_HUD); break;
            case "spotify": ids = Collections.singletonList(BedwarsHudRenderer.SPOTIFY_HUD); break;
            case "fps": ids = Collections.singletonList(BedwarsHudRenderer.FPS_HUD); break;
            case "cps": ids = Collections.singletonList(BedwarsHudRenderer.CPS_HUD); break;
            case "ping": ids = Collections.singletonList(BedwarsHudRenderer.PING_HUD); break;
            default: return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (String id : ids) {
            if (HudModules.ids().contains(id)) out.add(id);
        }
        return out;
    }

    /**
     * Every schema module and row, and the footer's Reset Positions. The scoreboard and tab list are HUD items, sized
     * with Edit HUD's corner resize, so the Settings page has no size rows for them.
     */
    @Override
    public boolean has(String id) {
        return SheetSchema.module(id) != null || SheetSchema.row(id) != null || SheetLayout.RESET_POSITIONS_ID.equals(id);
    }

    @Override
    public boolean on(String id) {
        ClientSettings c = settings();
        String item = SheetSchema.hudItem(id);
        if (item != null) return HudModules.background(c, item);
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Stored<Boolean> flag = SheetSchema.flag(id);
        return flag != null && flag.get(c);
    }

    @Override
    public void setOn(String id, boolean v) {
        ClientSettings c = settings();
        String item = SheetSchema.hudItem(id);
        if (item != null) {
            HudModules.setBackground(c, item, v);
            c.save();
            return;
        }
        // A module switched on: its items come back where they were (the nearest free spot if that is covered now), or
        // take their first free Auto spot if never moved. Switched off: the other Auto items are pinned first, as Edit
        // HUD's Hide does, so they don't close up the gap. Either way nothing else moves.
        boolean change = v != on(id);
        List<String> items = change ? hudIdsShownBy(id) : Collections.<String>emptyList();
        if (!items.isEmpty()) {
            if (v) BedwarsHudRenderer.show(Minecraft.getMinecraft(), c, items);
            else BedwarsHudRenderer.pinShownAuto(Minecraft.getMinecraft(), c, items);
        }
        SheetSchema.Stored<Boolean> flag = SheetSchema.flag(id);
        if (flag == null) return;
        flag.set(c, v);
        switch (id) {
            case "motionBlur":
                if (!v) MotionBlur.release(); // frees the texture and program; the hook then never touches GL
                break;
            case "wTapSound":
                if (v) CombatFeedback.ding(); // switched on: what it sounds and looks like
                break;
            case "comboCounter":
            case "comboWTaps":
                if (v) CombatFeedback.tryCombo();
                break;
            case "tagUtils":
            case "tagUrchin":
                StatsCache.invalidateUrchinResolution();
                break;
            default:
                break;
        }
        c.save();
    }

    @Override
    public String choice(String id) {
        ClientSettings c = settings();
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Row r = SheetSchema.row(id);
        return r == null || r.choice() == null ? "" : r.choice().get(c);
    }

    @Override
    public void setChoice(String id, String option) {
        ClientSettings c = settings();
        SheetSchema.Row r = SheetSchema.row(id);
        String[] opts = r.options(); // an unknown or null id throws here, as it always did
        int i = 0;
        while (i < opts.length && !opts[i].equals(option)) i++;
        if (i == opts.length) return;
        if (r.choice() == null) return;
        r.choice().set(c, i, option);
        c.save();
    }

    @Override
    public int color(String id) {
        ClientSettings c = settings();
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Row r = SheetSchema.row(id);
        return r == null || r.tint() == null ? 0xFFFFFF : r.tint().get(c);
    }

    /** Like a number, a colour is written by {@link #save()}: a drag across the picker writes the file once. */
    @Override
    public void setColor(String id, int rgb) {
        ClientSettings c = settings();
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Row r = SheetSchema.row(id);
        if (r != null && r.tint() != null) r.tint().set(c, rgb);
    }

    @Override
    public double number(String id) {
        ClientSettings c = settings();
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Row r = SheetSchema.row(id);
        return r == null || r.number() == null ? 0 : r.number().get(c);
    }

    @Override
    public void setNumber(String id, double v) {
        ClientSettings c = settings();
        if (id == null) throw new NullPointerException(); // as the switch on the id did
        SheetSchema.Row r = SheetSchema.row(id);
        if (r != null && r.number() != null) r.number().set(c, v);
        if ("comboSize".equals(id)) CombatFeedback.trySize();
    }

    @Override
    public void save() {
        settings().save();
    }

    @Override
    public String keyLabel(String id) {
        int code = keyCode(settings(), id);
        return SessionHoldKey.displayName(code, code > 0 ? Keyboard.getKeyName(code) : null);
    }

    /** Store a key row's binding (0 clears it). */
    void setKey(String id, int binding) {
        ClientSettings c = settings();
        switch (id) {
            case "rewindMarkerKey": c.rewindMarkerKey = binding; break;
            case "rewindCleanKey": c.rewindCleanViewKey = binding; break;
            default: c.sessionStatsKeyCode = binding; break;
        }
        c.save();
    }

    /** The binding key row {@code id} shows: Rewind's two keys, else the Session Stats key. */
    private static int keyCode(ClientSettings c, String id) {
        switch (id) {
            case "rewindMarkerKey": return c.rewindMarkerKey;
            case "rewindCleanKey": return c.rewindCleanViewKey;
            default: return c.sessionStatsKeyCode;
        }
    }

    @Override
    public void run(String id) {
        if ("sessionReset".equals(id)) SessionStatsWatch.reset();
        else if (SheetLayout.RESET_POSITIONS_ID.equals(id)) resetPositions();
        else if ("rewindOpenFolder".equals(id)) RewindDir.open();
    }

    /** Reset Positions from the settings menu: the default layout, saved, and undoable in the next Edit HUD (D7). */
    private static void resetPositions() {
        ClientSettings c = settings();
        Map<String, HudModuleState> before = HudModules.snapshot(c);
        BedwarsHudRenderer.resetPositions(Minecraft.getMinecraft(), c);
        c.save();
        EditHudGui.offerUndo(before, HudModules.snapshot(c));
    }
}
