package com.bedwarsqol.rewind.watch;

import com.mojang.authlib.properties.Property;
import net.minecraft.block.Block;
import net.minecraft.block.ITileEntityProvider;
import net.minecraft.block.material.Material;
import net.minecraft.client.entity.EntityOtherPlayerMP;
import net.minecraft.client.gui.ChatLine;
import net.minecraft.client.gui.GuiIngame;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.client.gui.GuiPlayerTabOverlay;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.entity.DataWatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.ai.attributes.IAttributeInstance;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.potion.PotionEffect;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.Rotations;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.MapData;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Everything a playback shows at one moment, as {@code group | thing | field} to a value, so two ways to the same
 * tick can be compared. {@link #differences} names groups and fields with counts only: a recording's names and chat
 * never leave it.
 */
final class GameState {

    private final Map<String, Object> values = new TreeMap<String, Object>();
    private final Set<String> chance = new TreeSet<String>();
    private final Map<Long, char[][]> blocks = new TreeMap<Long, char[][]>();
    private final Map<Long, byte[][]> light = new TreeMap<Long, byte[][]>();

    private GameState() {
    }

    static GameState of(HeadlessGame g) {
        GameState s = new GameState();
        s.entities(g);
        s.world(g.mc.theWorld);
        s.board(g.mc.theWorld.getScoreboard());
        s.screen(g);
        s.camera(g);
        return s;
    }

    private void put(String group, Object thing, String field, Object value) {
        values.put(group + "|" + thing + "|" + field, value instanceof Number ? value : String.valueOf(value));
    }

    // ------------------------------------------------------------------ reading

    private void entities(HeadlessGame g) {
        WorldClient w = g.mc.theWorld;
        Set<?> known = (Set<?>) HeadlessGame.get(WorldClient.class, w, "entityList");
        for (Entity e : w.loadedEntityList) {
            if (e == g.mc.thePlayer) {
                continue;
            }
            String kind = e.getClass().getSimpleName();
            String id = kind + " " + e.getEntityId();
            put("entity", id, "loaded", true);
            put("entity", id, "dead", e.isDead);
            put("entity", id, "x", e.posX);
            put("entity", id, "y", e.posY);
            put("entity", id, "z", e.posZ);
            put("entity", id, "yaw", (double) e.rotationYaw);
            put("entity", id, "pitch", (double) e.rotationPitch);
            put("entity", id, "ground", e.onGround);
            put("entity", id, "rides", e.ridingEntity == null ? "" : e.ridingEntity.getEntityId());
            for (DataWatcher.WatchableObject o : e.getDataWatcher().getAllWatched()) {
                put("entity", id, "data" + o.getDataValueId(), data(o.getObject()));
            }
            if (g.byChance.contains(e)) {
                for (String f : new String[]{"x", "y", "z", "ground"}) {
                    chance.add("entity|" + id + "|" + f);
                }
            }
            if (e.isInsideOfMaterial(Material.water)) {
                chance.add("entity|" + id + "|data1"); // its air, which the client counts down by itself; never drawn
            }
            if (e instanceof EntityItem) {
                put("entity", id, "stack", stack(((EntityItem) e).getEntityItem()));
            }
            if (!(e instanceof EntityLivingBase)) {
                continue;
            }
            EntityLivingBase l = (EntityLivingBase) e;
            boolean random = l.rotationYawHead >= 0 && l.rotationYawHead <= Math.PI * 2; // vanilla's constructor rolls it
            put("entity", id, "head", random ? 0.0 : (double) l.rotationYawHead);
            put("entity", id, "body", (double) l.renderYawOffset);
            put("entity", id, "health", (double) l.getHealth());
            put("entity", id, "death ticks", (double) l.deathTime);
            put("entity", id, "hurt ticks", (double) l.hurtTime);
            put("entity", id, "swing", l.isSwingInProgress + " " + l.swingProgressInt);
            for (int i = 0; i < 5; i++) {
                put("entity", id, "wears" + i, stack(l.getEquipmentInSlot(i)));
            }
            if (l instanceof EntityOtherPlayerMP && !(l instanceof RewindSelfPuppet)) { // seen when riding them
                put("entity", id, "bob", (double) ((EntityPlayer) l).cameraYaw);
                put("entity", id, "bob pitch", (double) l.cameraPitch);
                if (pushed(l.motionX) || pushed(l.motionY) || pushed(l.motionZ)) { // vanilla lets a mob or water do it
                    chance.add("entity|" + id + "|bob");
                    chance.add("entity|" + id + "|bob pitch");
                }
            }
            if (l instanceof EntityPlayer) {
                put("entity", id, "sleeps", l.isPlayerSleeping() + " " + ((EntityPlayer) l).playerLocation + " " + l.width);
            }
            for (PotionEffect p : l.getActivePotionEffects()) {
                put("effect", id, "" + p.getPotionID(), p.getAmplifier() + " " + p.getIsShowParticles() + " "
                        + p.getIsPotionDurationMax());
                put("effect", id, p.getPotionID() + " ticks", (double) p.getDuration());
            }
            for (IAttributeInstance a : l.getAttributeMap().getAllAttributes()) {
                String name = a.getAttribute().getAttributeUnlocalizedName();
                if (!name.equals("zombie.spawnReinforcements")) { // the constructor rolls it, only the server reads it
                    put("attribute", id, name, a.getAttributeValue());
                }
            }
        }
        for (Object o : known) { // in a chunk that is not loaded: vanilla spawns it with the chunk
            Entity e = (Entity) o;
            if (!w.loadedEntityList.contains(e) && !e.isDead && !(e instanceof RewindCamera)) {
                put("waiting", e.getClass().getSimpleName() + " " + e.getEntityId(), "waits", true);
            }
        }
    }

    private static String data(Object value) {
        if (value instanceof Rotations) {
            Rotations r = (Rotations) value;
            return r.getX() + " " + r.getY() + " " + r.getZ();
        }
        return value instanceof ItemStack ? stack((ItemStack) value) : String.valueOf(value);
    }

    static String stack(ItemStack s) {
        return s == null ? "" : s.writeToNBT(new NBTTagCompound()).toString();
    }

    private void world(WorldClient w) {
        put("world", "", "time", w.getWorldTime());
        put("world", "", "total", w.getTotalWorldTime());
        put("world", "", "cycle", w.getGameRules().getBoolean("doDaylightCycle"));
        put("world", "", "raining", w.getWorldInfo().isRaining());
        put("world", "", "rain", (double) w.getRainStrength(1f));
        put("world", "", "thunder", (double) w.getThunderStrength(1f));
        put("world", "", "difficulty", w.getDifficulty());
        put("world", "", "spawn", w.getSpawnPoint());
        put("world", "", "border", w.getWorldBorder().getCenterX() + " " + w.getWorldBorder().getCenterZ() + " "
                + w.getWorldBorder().getDiameter() + " " + w.getWorldBorder().getWarningDistance() + " "
                + w.getWorldBorder().getWarningTime() + " " + w.getWorldBorder().getSize());
        put("world", "", "dimension", w.provider.getDimensionId());
        @SuppressWarnings("unchecked")
        List<Chunk> chunks = (List<Chunk>) HeadlessGame.get(ChunkProviderClient.class, w.getChunkProvider(),
                "chunkListing");
        for (Chunk c : chunks) {
            if (w.getChunkFromChunkCoords(c.xPosition, c.zPosition) != c) {
                continue; // loaded again without an unload: vanilla forgets the old one here
            }
            long key = (long) c.xPosition << 32 | c.zPosition & 0xFFFFFFFFL;
            char[][] states = new char[16][];
            byte[][] lights = new byte[32][];
            for (int y = 0; y < 16; y++) {
                ExtendedBlockStorage s = c.getBlockStorageArray()[y];
                if (s != null) {
                    states[y] = s.getData().clone();
                    lights[y] = s.getBlocklightArray().getData().clone();
                    lights[16 + y] = s.getSkylightArray() == null ? null : s.getSkylightArray().getData().clone();
                }
            }
            blocks.put(key, states);
            light.put(key, lights);
            put("biome", key, "biomes", Arrays.hashCode(c.getBiomeArray()));
            for (TileEntity t : c.getTileEntityMap().values()) {
                NBTTagCompound nbt = new NBTTagCompound();
                t.writeToNBT(nbt);
                String at = t.getPos().toString();
                if (untouched(w, t, nbt)) {
                    continue; // vanilla makes one like it when somebody asks for it
                }
                put("block entity", at, "nbt", nbt);
                if (t instanceof TileEntityChest) {
                    put("block entity", at, "open", ((TileEntityChest) t).numPlayersUsing);
                    put("block entity", at, "lid", (double) ((TileEntityChest) t).lidAngle);
                }
            }
        }
        for (int id = 0; id < 4096; id++) {
            MapData m = (MapData) w.loadItemData(MapData.class, "map_" + id);
            if (m != null && !(m.mapDecorations.isEmpty() && Arrays.equals(m.colors, new byte[1 << 14]))) { // empty: as none
                put("map", id, "colors", Arrays.hashCode(m.colors));
                put("map", id, "icons", m.mapDecorations.size());
            }
        }
    }

    private static boolean untouched(WorldClient w, TileEntity t, NBTTagCompound nbt) {
        TileEntityChest chest = t instanceof TileEntityChest ? (TileEntityChest) t : null;
        if (chest != null && (chest.numPlayersUsing != 0 || chest.lidAngle != 0f)) {
            return false;
        }
        Block block = w.getBlockState(t.getPos()).getBlock();
        TileEntity fresh = block instanceof ITileEntityProvider
                ? ((ITileEntityProvider) block).createNewTileEntity(w, t.getBlockMetadata()) : null;
        if (fresh == null) {
            return false;
        }
        fresh.setPos(t.getPos());
        NBTTagCompound empty = new NBTTagCompound();
        fresh.writeToNBT(empty);
        return empty.equals(nbt);
    }

    private void board(Scoreboard b) {
        for (ScoreObjective o : b.getScoreObjectives()) {
            put("objective", o.getName(), "is", o.getDisplayName() + " " + o.getRenderType());
        }
        for (Score s : b.getScores()) {
            if (s.getObjective() != null) { // vanilla keeps one of an objective that is not there; nothing shows it
                put("score", s.getPlayerName() + " " + s.getObjective().getName(), "points", s.getScorePoints());
            }
        }
        for (int i = 0; i < 19; i++) {
            ScoreObjective o = b.getObjectiveInDisplaySlot(i);
            put("objective", "slot " + i, "shows", o == null ? "" : o.getName());
        }
        for (ScorePlayerTeam t : b.getTeams()) {
            put("team", t.getRegisteredName(), "is", t.getTeamName() + "/" + t.getColorPrefix() + "/"
                    + t.getColorSuffix() + "/" + t.getChatFormat() + t.getAllowFriendlyFire()
                    + t.getSeeFriendlyInvisiblesEnabled() + t.getNameTagVisibility());
            put("team", t.getRegisteredName(), "members", new TreeSet<String>(t.getMembershipCollection()));
            for (String member : t.getMembershipCollection()) {
                put("team of", member, "team", b.getPlayersTeam(member) == null ? ""
                        : b.getPlayersTeam(member).getRegisteredName());
            }
        }
    }

    private static String textures(NetworkPlayerInfo i) {
        StringBuilder b = new StringBuilder();
        for (Property p : i.getGameProfile().getProperties().values()) {
            b.append(p.getName()).append(p.getValue()).append(p.getSignature());
        }
        return b.toString();
    }

    private static String text(Object component) {
        return component == null ? "" : IChatComponent.Serializer.componentToJson((IChatComponent) component);
    }

    private void screen(HeadlessGame g) {
        for (NetworkPlayerInfo i : g.connection.handler().getPlayerInfoMap()) {
            Object id = i.getGameProfile().getId();
            put("tab", id, "name", i.getGameProfile().getName() + textures(i));
            put("tab", id, "mode", i.getGameType());
            put("tab", id, "ping", i.getResponseTime());
            put("tab", id, "shows", text(i.getDisplayName()));
        }
        GuiIngame gui = g.mc.ingameGUI;
        put("tab", "", "header", text(HeadlessGame.get(GuiPlayerTabOverlay.class, gui.getTabList(), "header")));
        put("tab", "", "footer", text(HeadlessGame.get(GuiPlayerTabOverlay.class, gui.getTabList(), "footer")));
        int n = 0;
        for (Object o : (List<?>) HeadlessGame.get(GuiNewChat.class, gui.getChatGUI(), "chatLines")) {
            ChatLine c = (ChatLine) o;
            put("chat", n, "text", text(c.getChatComponent()));
            put("chat", n++, "at", c.getUpdatedCounter());
        }
        put("chat", "", "drawn", ((List<?>) HeadlessGame.get(GuiNewChat.class, gui.getChatGUI(), "drawnChatLines"))
                .size());
        put("title", "", "updates", gui.getUpdateCounter());
        for (String f : new String[]{"displayedTitle", "displayedSubTitle", "titlesTimer", "titleFadeIn",
                "titleDisplayTime", "titleFadeOut", "recordPlayingUpFor"}) {
            put("title", "", f, HeadlessGame.get(GuiIngame.class, gui, f));
        }
        put("title", "", "bar", (Integer) HeadlessGame.get(GuiIngame.class, gui, "recordPlayingUpFor") > 0
                ? HeadlessGame.get(GuiIngame.class, gui, "recordPlaying") : "");
    }

    private void camera(HeadlessGame g) {
        RewindCamera c = (RewindCamera) g.mc.thePlayer;
        put("camera", "", "id", c.getEntityId());
        InventoryPlayer inv = c.inventory;
        for (int i = 0; i < inv.getSizeInventory(); i++) {
            put("camera", "slot " + i, "stack", stack(inv.getStackInSlot(i)));
        }
        put("camera", "", "cursor", stack(inv.getItemStack()));
        put("camera", "", "held", inv.currentItem);
        put("camera", "", "health", (double) c.getHealth());
        put("camera", "", "maxHealth", (double) c.getMaxHealth());
        put("camera", "", "food", c.getFoodStats().getFoodLevel() + " " + c.getFoodStats().getSaturationLevel());
        put("camera", "", "xp", c.experienceLevel + " " + c.experienceTotal + " " + c.experience);
        put("camera", "", "hurt", c.hurtTime);
        put("camera", "", "swing", c.isSwingInProgress + " " + c.swingProgressInt);
        put("camera", "", "using", c.getItemInUseCount() + " " + stack(c.getItemInUse()));
        put("camera", "", "x", c.posX);
        put("camera", "", "y", c.posY);
        put("camera", "", "z", c.posZ);
        put("camera", "", "yaw", (double) c.rotationYaw);
        put("camera", "", "pitch", (double) c.rotationPitch);
        for (DataWatcher.WatchableObject o : c.getDataWatcher().getAllWatched()) {
            put("camera", "", "data" + o.getDataValueId(), data(o.getObject()));
        }
        put("camera", "", "walked", (double) c.distanceWalkedModified); // where the view's bob is in its swing
        put("camera", "", "walked before", (double) c.prevDistanceWalkedModified);
        put("camera", "", "bob", (double) c.cameraYaw);
        put("camera", "", "bob pitch", (double) c.cameraPitch);
        put("camera", "", "nausea", (double) c.timeInPortal);
        put("camera", "", "mode", g.mc.playerController.getCurrentGameType() + " " + g.sink.recordedGameType() + " "
                + g.sink.recordedEntityId());
        Container open = c.openContainer;
        boolean window = open != c.inventoryContainer;
        put("window", "", "open", window ? open.windowId + " " + open.inventorySlots.size() : "");
        for (int i = 0; window && i < open.inventorySlots.size(); i++) {
            put("window", i, "stack", stack(open.getSlot(i).getStack()));
        }
        RecordedScreenHolder holder = RewindCamera.screenHolder();
        put("window", "", "drawn", HeadlessGame.get(RecordedScreens.class, holder, "windowScreen") != null);
        DigState dig = DigPart.instance().state();
        put("dig", "", "state", dig.hitting() + " " + dig.shown() + " " + (dig.shown() ? dig.shownPos() : 0));
        put("play", "", "ticks", g.session.ticks().ticksRun());
        put("play", "", "time", g.session.renderTimeUs());
        put("play", "", "applied from", g.session.feeder().nextTick());
        put("play", "", "ended", g.session.feeder().endedAtTick());
    }

    /** Not a speed as a packet has it, in 1/8000 of a block a tick. */
    private static boolean pushed(double motion) {
        return Math.abs(motion * 8000.0 - Math.rint(motion * 8000.0)) > 1e-6;
    }

    // ------------------------------------------------------------------ comparing

    /** One allowed difference: null when {@code a} and {@code b} may stand for the same picture. */
    private static boolean same(String key, Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (!(a instanceof Double) || !(b instanceof Double)) {
            return a.equals(b);
        }
        String field = key.substring(key.lastIndexOf('|') + 1);
        double d = Math.abs((Double) a - (Double) b);
        if (field.equals("yaw") || field.equals("pitch") || field.equals("head") || field.equals("body")) {
            d %= 360.0;
            d = Math.min(d, 360.0 - d);
            return d <= (field.equals("body") ? BODY : 1.5); // an angle travels as 1/256 of a turn
        }
        if (field.equals("nausea")) {
            return d <= 0.1 + 1e-6; // it follows the effect's ticks, 0.05 each
        }
        if (field.endsWith(" ticks")) {
            return d <= 2; // an entity whose chunk goes and comes waits a tick or two for vanilla to add it again
        }
        return d <= (field.equals("x") || field.equals("y") || field.equals("z") ? 1.0 / 32 + 1e-6 : 1e-6);
    }

    /**
     * The chest turns after the steps and stays within 75 degrees of the head, so it depends on every step since the
     * spawn; after a jump back it follows the steps of the last seconds.
     */
    private static final double BODY = 150.0;

    /** What differs between two full replays of the same ticks: vanilla rolled dice there. */
    Set<String> rolled(GameState again) {
        Set<String> out = new TreeSet<String>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            if (!same(e.getKey(), e.getValue(), again.values.get(e.getKey()))) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    Map<String, Integer> differences(GameState other) {
        return differences(other, Collections.<String>emptySet());
    }

    /**
     * Group, field (and entity kind) of everything that differs, with how often. {@code this} is the reference;
     * {@code rolled}: keys not to compare.
     */
    Map<String, Integer> differences(GameState other, Set<String> rolled) {
        Map<String, Integer> out = new TreeMap<String, Integer>();
        Set<String> keys = new TreeSet<String>(values.keySet());
        keys.addAll(other.values.keySet());
        keys.removeAll(rolled);
        keys.removeAll(chance);
        for (String k : keys) {
            Object a = values.get(k);
            Object b = other.values.get(k);
            if (a == null && k.startsWith("entity|EntityArrow ")) {
                continue; // the server has it in a wall; in the replay the client had it hit a player on the way
            }
            if (!same(k, a, b)) {
                out.merge(name(k) + (a == null ? " extra" : b == null ? " missing" : ""), 1, Integer::sum);
            }
        }
        Set<Long> chunks = new TreeSet<Long>(blocks.keySet());
        chunks.addAll(other.blocks.keySet());
        for (Long c : chunks) {
            char[][] a = blocks.get(c);
            char[][] b = other.blocks.get(c);
            if (a == null || b == null) {
                out.merge(a == null ? "chunk extra" : "chunk missing", 1, Integer::sum);
                continue;
            }
            for (int y = 0; y < 16; y++) {
                for (int i = 0; i < 4096; i++) {
                    if ((a[y] == null ? 0 : a[y][i]) != (b[y] == null ? 0 : b[y][i])) {
                        out.merge("block", 1, Integer::sum);
                    }
                }
            }
        }
        return out;
    }

    /** Light values (0-15) in chunks both have: {block light that differs, sky light that differs, compared}. */
    long[] lightDifferences(GameState other) {
        long[] n = new long[3];
        for (Map.Entry<Long, byte[][]> e : light.entrySet()) {
            byte[][] b = other.light.get(e.getKey());
            for (int i = 0; b != null && i < 32; i++) {
                byte[] x = e.getValue()[i];
                byte[] y = b[i];
                for (int j = 0; x != null && y != null && j < x.length; j++) {
                    n[2] += 2;
                    n[i / 16] += ((x[j] ^ y[j]) & 0x0F) != 0 ? 1 : 0;
                    n[i / 16] += ((x[j] ^ y[j]) & 0xF0) != 0 ? 1 : 0;
                }
            }
        }
        return n;
    }

    /** The group and field; of the thing only an entity's kind. */
    private static String name(String key) {
        String group = key.substring(0, key.indexOf('|'));
        String thing = key.substring(key.indexOf('|') + 1, key.lastIndexOf('|'));
        String field = key.substring(key.lastIndexOf('|') + 1);
        boolean entity = group.equals("entity") || group.equals("waiting") || group.equals("effect")
                || group.equals("attribute");
        return group + (entity ? " " + thing.substring(0, thing.indexOf(' ')) : "") + " " + field;
    }

    /** Effects that differ: amplifier, particles, ticks left, of both. */
    List<String> effects(GameState reference) {
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Object> e : reference.values.entrySet()) {
            if (e.getKey().startsWith("effect|") && !e.getValue().equals(values.get(e.getKey()))) {
                out.add(e.getValue() + " / " + values.get(e.getKey()));
            }
        }
        return out;
    }

    /** For looking into one difference: both values of the first few keys of a kind; only for numbers. */
    List<String> numbers(GameState other, String kind, int max) {
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Object b = other.values.get(e.getKey());
            if (out.size() < max && name(e.getKey()).equals(kind) && e.getValue() instanceof Number
                    && b instanceof Number && !same(e.getKey(), e.getValue(), b)) {
                out.add(e.getValue() + " / " + b);
            }
        }
        return out;
    }
}
