package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.rewind.RecordingMeta;
import com.bedwarsqol.rewind.RewindFormat.Cursor;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiIngame;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.MapItemRenderer;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.particle.EffectRenderer;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.stream.IStream;
import net.minecraft.client.stream.NullStream;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Bootstrap;
import net.minecraft.profiler.Profiler;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.Session;
import net.minecraft.world.storage.MapData;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;

import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Rewind playback with no window and vanilla's own world: the production {@link PlaybackSession}, {@link PlaybackSink}
 * and playback parts, vanilla's {@code NetHandlerPlayClient} on the socketless {@link PlaybackConnection}, a real
 * {@link WorldClient} with real chunks and entities, and the client tick's world part in vanilla's order. The renderer,
 * particles, sounds, fonts and map pictures are empty stand-ins, and no mixin is applied. Nothing it plays is printed:
 * vanilla's own log is off.
 */
final class HeadlessGame implements AutoCloseable {

    private static final GameProfile VIEWER = new GameProfile(new UUID(7L, 8L), "FakeViewer");

    // ------------------------------------------------------------------ the client

    static final class Mc extends Minecraft {
        Mc() {
            super(null); // never run: allocated
        }

        @Override
        public boolean isUnicode() {
            return false;
        }

        /** Vanilla's method without the loading screen, the renderer, resource packs and {@code System.gc}. */
        @Override
        public void loadWorld(WorldClient w, String message) {
            setRenderViewEntity(null);
            theWorld = w;
            if (w == null) {
                thePlayer = null;
                return;
            }
            if (thePlayer == null) {
                thePlayer = new RewindCamera(this, w, handlerOf(w), null);
                playerController.flipPlayer(thePlayer);
            }
            thePlayer.preparePlayerToSpawn();
            w.spawnEntityInWorld(thePlayer);
            playerController.setPlayerCapabilities(thePlayer);
            setRenderViewEntity(thePlayer);
        }

        @Override
        public void loadWorld(WorldClient w) {
            loadWorld(w, "");
        }

        @Override
        public void setDimensionAndSpawnPlayer(int dimension) {
            theWorld.setInitialSpawnLocation();
            theWorld.removeAllEntities();
            RewindCamera old = (RewindCamera) thePlayer;
            theWorld.removeEntity(old);
            thePlayer = new RewindCamera(this, theWorld, old.sendQueue, null);
            thePlayer.getDataWatcher().updateWatchedObjectsFromList(old.getDataWatcher().getAllWatched());
            thePlayer.dimension = dimension;
            setRenderViewEntity(thePlayer);
            thePlayer.preparePlayerToSpawn();
            theWorld.spawnEntityInWorld(thePlayer);
            playerController.flipPlayer(thePlayer);
            thePlayer.setEntityId(old.getEntityId());
            playerController.setPlayerCapabilities(thePlayer);
        }

        @Override
        public void displayGuiScreen(GuiScreen screen) {
        }

        @Override
        public IStream getTwitchStream() {
            return STREAM;
        }
    }

    private static final IStream STREAM = new NullStream(new Throwable("no stream"));

    private static net.minecraft.client.network.NetHandlerPlayClient handlerOf(WorldClient w) {
        try {
            Field f = WorldClient.class.getDeclaredField("sendQueue");
            f.setAccessible(true);
            return (net.minecraft.client.network.NetHandlerPlayClient) f.get(w);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static final class Settings extends GameSettings {
        @Override
        public void sendSettingsToServer() {
        }
    }

    static final class Particles extends EffectRenderer {
        Particles() {
            super(null, null); // never run: allocated
        }

        @Override
        public void addEffect(EntityFX fx) {
        }

        @Override
        public void clearEffects(net.minecraft.world.World world) {
        }

        @Override
        public void emitParticleAtEntity(Entity e, EnumParticleTypes type) {
        }

        @Override
        public void addBlockDestroyEffects(BlockPos pos, net.minecraft.block.state.IBlockState state) {
        }

        @Override
        public void addBlockHitEffects(BlockPos pos, net.minecraft.util.EnumFacing side) {
        }
    }

    static final class Sounds extends SoundHandler {
        Sounds() {
            super(null, null); // never run: allocated
        }

        @Override
        public void playSound(ISound sound) {
        }

        @Override
        public void playDelayedSound(ISound sound, int delay) {
        }

        @Override
        public void stopSounds() {
        }
    }

    static final class Maps extends MapItemRenderer {
        Maps() {
            super(null); // never run: allocated
        }

        @Override
        public void updateMapTexture(MapData data) {
        }
    }

    static final class Renderer extends EntityRenderer {
        Renderer() {
            super(null, null); // never run: allocated
        }

        @Override
        public MapItemRenderer getMapItemRenderer() {
            return MAPS;
        }
    }

    private static final MapItemRenderer MAPS = allocate(Maps.class);

    /** The cracks and nothing else. */
    static final class Terrain extends RenderGlobal {
        Terrain() {
            super(null); // never run: allocated
        }

        @Override
        public void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {
        }
    }

    /** Every character is 6 pixels wide (chat lines are wrapped at the same place in every run). */
    static final class Font extends FontRenderer {
        Font() {
            super(null, null, null, false); // never run: allocated
        }

        @Override
        public int getStringWidth(String text) {
            return text == null ? 0 : text.length() * 6;
        }

        @Override
        public int getCharWidth(char c) {
            return 6;
        }

        @Override
        public String trimStringToWidth(String text, int width, boolean reverse) {
            int n = Math.min(text.length(), Math.max(0, width / 6));
            return reverse ? text.substring(text.length() - n) : text.substring(0, n);
        }

        @Override
        public String trimStringToWidth(String text, int width) {
            return trimStringToWidth(text, width, false);
        }
    }

    // ------------------------------------------------------------------ the session's client operations

    /** {@link RewindPlayback}'s operations on {@link Mc}, with a clock and timer the test moves. */
    class Ops implements ClientOps {
        LoadedRecording recording;
        long nanos = 1_000_000_000L;
        boolean realClock;
        int elapsed;
        float partial;
        boolean paused;
        float timerSpeed = 1f;
        int thirdPerson;
        boolean hideGui;
        boolean showDebug;
        boolean smoothCamera;
        int difficulty = 2;
        int newConnections;
        int worldsKept;
        /** As before jumps back kept the world. */
        boolean alwaysRebuild;
        int cards;
        final List<String> log = new ArrayList<String>();

        @Override public RecordingMeta readMeta(String id) { return null; }
        @Override public boolean connected() { return false; }
        @Override public void disconnect() { }
        @Override public void settleRecorder() { }
        @Override public void showLoading() { cards++; }
        @Override public void showViewer() { }
        @Override public void startLoad(String id, PlaybackSession.Load load) { load.succeed(recording); }

        @Override
        public void resetGui() {
            HeadlessGame.this.resetGui();
        }

        @Override
        public void newConnection() {
            newConnections++;
            mc.loadWorld(null);
            if (connection != null) connection.close();
            connection = PlaybackConnection.open(mc, Identity.connectionProfile(VIEWER));
            sink = new PlaybackSink(mc, connection);
            setSink(sink);
            RewindPlayback.partsRestart();
        }

        @Override
        public boolean keepWorld() {
            if (alwaysRebuild) return false;
            worldsKept++;
            sink = KeptWorld.begin(mc, connection);
            setSink(sink);
            RewindPlayback.partsRestart();
            return true;
        }

        @Override
        public void worldKept(long from, int titleTicks, float walked, float nausea) {
            sink.worldKept();
            CameraStatePart.instance().resume(session.recording(), from, walked, nausea);
            set(GuiIngame.class, mc.ingameGUI, "titlesTimer", titleTicks);
        }

        @Override public PacketSink sink() { return sink == null ? null : watched; }
        @Override public boolean worldPresent() { return mc.theWorld != null; }
        @Override public boolean gamePaused() { return paused; }
        @Override public int elapsedTicks() { return elapsed; }
        @Override public void setElapsedTicks(int ticks) { elapsed = ticks; }
        @Override public void setPartialTicks(float p) { partial = p; }
        @Override public long nanoTime() { return nanos; }

        @Override
        public void teardown() {
            mc.loadWorld(null);
            RewindPlayback.partsExit();
        }

        @Override public void clearTitlesAndBossBar() { }
        @Override public void openTitle() { }
        @Override public void openRejoin() { }
        @Override public void openGallery() { }
        @Override public void log(String line) { log.add(line); }
        @Override public void exportStart() { RewindPlayback.partsExportStart(); }
        @Override public float timerSpeed() { return timerSpeed; }
        @Override public void setTimerSpeed(float speed) { timerSpeed = speed; }
        @Override public int thirdPersonView() { return thirdPerson; }
        @Override public void setThirdPersonView(int view) { thirdPerson = view; }
        @Override public boolean hideGui() { return hideGui; }
        @Override public void setHideGui(boolean hide) { hideGui = hide; }
        @Override public boolean showDebugInfo() { return showDebug; }
        @Override public void setShowDebugInfo(boolean show) { showDebug = show; }
        @Override public boolean smoothCamera() { return smoothCamera; }
        @Override public void setSmoothCamera(boolean smooth) { smoothCamera = smooth; }
        @Override public int difficulty() { return difficulty; }
        @Override public void setDifficulty(int id) { difficulty = id; }
        @Override public void setGamePaused(boolean p) { paused = p; }
        @Override public Object copyChat() { return "chat"; }
        @Override public void restoreChat(Object saved) { }
        @Override public int updateCounter() { return mc.ingameGUI.getUpdateCounter(); }
        @Override public void setUpdateCounter(int c) { set(GuiIngame.class, mc.ingameGUI, "updateCounter", c); }
    }

    final Mc mc;
    final Ops ops;
    final PlaybackSession session;
    PlaybackConnection connection;
    PlaybackSink sink;
    /** Time in the feed (records decoded and handled, parts' ticks) and in the world tick, since the last reset. */
    long feedNanos;
    long tickNanos;

    /** What a handler threw, by packet id and place (never the packet's content): count. */
    final Map<String, Integer> thrown = new TreeMap<String, Integer>();
    /** {@link #sink}, with every exception counted in {@link #thrown} on its way to the feeder. */
    private final PacketSink watched = new PacketSink() {
        private RuntimeException count(int id, RuntimeException e) {
            StackTraceElement at = e.getStackTrace().length == 0 ? null : e.getStackTrace()[0];
            String key = "S" + Integer.toHexString(id) + " " + e.getClass().getSimpleName() + " " + at;
            thrown.merge(key, 1, Integer::sum);
            return e;
        }

        @Override
        public boolean apply(int packetId, byte[] buf, int off, int len) {
            try {
                boolean applied = sink.apply(packetId, buf, off, len);
                if (applied && (packetId == 0x0E || packetId == 0x12 || packetId == 0x18)) {
                    chance(packetId, new Cursor(buf, off, off + len));
                }
                return applied;
            } catch (RuntimeException e) {
                RuntimeException counted = count(packetId, e);
                if (packetId == 0x3B || packetId == 0x3E) {
                    return true; // removing an objective or team that is not there: the pack's mods let it pass
                }
                throw counted;
            }
        }

        @Override
        public boolean window(int packetId, byte[] buf, int off, int len) {
            try {
                return sink.window(packetId, buf, off, len);
            } catch (RuntimeException e) {
                throw count(packetId, e);
            }
        }

        @Override
        public void boundary(int packetId, byte[] buf, int off, int len) {
            sink.boundary(packetId, buf, off, len);
        }

        @Override
        public void resume(int packetId, byte[] buf, int off, int len, long tick) {
            sink.resume(packetId, buf, off, len, tick);
        }

        @Override
        public boolean sessionHook(int packetId, byte[] buf, int off, int len) {
            return sink.sessionHook(packetId, buf, off, len);
        }

        @Override
        public void local(int tag, long timeUs, byte[] buf, int off, int len) {
            sink.local(tag, timeUs, buf, off, len);
        }

        @Override
        public void timed(int tag, long timeUs, byte[] buf, int off, int len) {
            sink.timed(tag, timeUs, buf, off, len);
        }

        @Override
        public void sample(long tick, long timeUs) {
            sink.sample(tick, timeUs);
        }
    };

    private final Object previousMc;
    private final Object previousSession;
    private final Object previousSink;
    private final List<PlaybackPart> previousParts;
    private final RecordedScreenHolder previousHolder;
    private final ClientSettings savedConfig;

    static void bootstrap() {
        PrintStream out = System.out;
        Bootstrap.register();
        System.setOut(out);
        ((LoggerContext) LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(Level.OFF);
        ((LoggerContext) LogManager.getContext(false)).updateLoggers();
    }

    HeadlessGame() throws Exception {
        if (PlaybackGate.global().isMuted()) PlaybackGate.global().exit();
        mc = allocate(Mc.class);
        mc.displayWidth = 854;
        mc.displayHeight = 480;
        mc.gameSettings = new Settings();
        mc.gameSettings.guiScale = 2;
        mc.gameSettings.renderDistanceChunks = 10;
        mc.entityRenderer = allocate(Renderer.class);
        mc.renderGlobal = allocate(Terrain.class);
        mc.effectRenderer = allocate(Particles.class);
        mc.fontRendererObj = allocate(Font.class);
        mc.fontRendererObj.FONT_HEIGHT = 9;
        set(Minecraft.class, mc, "mcSoundHandler", allocate(Sounds.class));
        set(Minecraft.class, mc, "mcProfiler", new Profiler());
        set(Minecraft.class, mc, "mcThread", Thread.currentThread());
        set(Minecraft.class, mc, "session", new Session("FakeViewer", new UUID(7L, 8L).toString(), "0", "legacy"));
        previousMc = get(Minecraft.class, null, "theMinecraft");
        set(Minecraft.class, null, "theMinecraft", mc);
        mc.ingameGUI = new GuiIngame(mc);

        ops = new Ops();
        session = new PlaybackSession(ops, PlaybackGate.global());
        Object playback = get(RewindPlayback.class, null, "INSTANCE");
        previousSession = get(RewindPlayback.class, playback, "session");
        previousSink = get(RewindPlayback.class, playback, "sink");
        set(RewindPlayback.class, playback, "session", session);
        previousParts = new ArrayList<PlaybackPart>(RewindWiringTest.registry());
        previousHolder = RewindCamera.screenHolder();
        RewindWiringTest.registry().clear();
        failedParts().clear();
        BedwarsQol.wireRewindPlayback();
        savedConfig = BedwarsQol.config;
        BedwarsQol.config = null;
    }

    @Override
    public void close() throws Exception {
        try {
            if (session.state() != PlaybackSession.State.IDLE) {
                session.requestExit(PlaybackSession.Exit.TITLE);
                frame(0);
            }
        } finally {
            Object playback = get(RewindPlayback.class, null, "INSTANCE");
            set(RewindPlayback.class, playback, "session", previousSession);
            set(RewindPlayback.class, playback, "sink", previousSink);
            RewindWiringTest.registry().clear();
            RewindWiringTest.registry().addAll(previousParts);
            RewindCamera.setScreenHolder(previousHolder);
            failedParts().clear();
            set(Minecraft.class, null, "theMinecraft", previousMc);
            BedwarsQol.config = savedConfig;
            RewindPlayback.view().reset();
            CameraController.selectYourView();
            if (connection != null) connection.close();
            if (PlaybackGate.global().isMuted()) PlaybackGate.global().exit();
        }
    }

    private static void setSink(PlaybackSink s) {
        set(RewindPlayback.class, get(RewindPlayback.class, null, "INSTANCE"), "sink", s);
    }

    /** Parts whose hook threw (their class names). */
    @SuppressWarnings("unchecked")
    static Map<PlaybackPart, Boolean> failedParts() {
        return (Map<PlaybackPart, Boolean>) get(RewindPlayback.class, null, "FAILED");
    }

    void resetGui() {
        GuiIngame gui = mc.ingameGUI;
        gui.getChatGUI().clearChatMessages();
        gui.displayTitle(null, null, -1, -1, -1);
        gui.setDefaultTitlesTimes();
        set(GuiIngame.class, gui, "titlesTimer", 0);
        set(GuiIngame.class, gui, "displayedTitle", "");
        set(GuiIngame.class, gui, "displayedSubTitle", "");
        set(GuiIngame.class, gui, "recordPlaying", "");
        set(GuiIngame.class, gui, "recordPlayingUpFor", 0);
        set(GuiIngame.class, gui, "recordIsPlaying", false);
        set(GuiIngame.class, gui, "updateCounter", 0);
        set(GuiIngame.class, gui, "remainingHighlightTicks", 0);
        gui.resetPlayersOverlayFooterHeader();
    }

    // ------------------------------------------------------------------ the game loop

    /** Opens {@code r} (the game owns it from here) and runs to its start. */
    void open(LoadedRecording r) {
        ops.recording = r;
        session.open("headless");
        for (int i = 0; i < 1_000_000 && session.state() != PlaybackSession.State.WATCHING; i++) {
            frame(1);
        }
        if (session.state() != PlaybackSession.State.WATCHING) {
            throw new AssertionError("not watching: " + session.state() + " " + session.lastFailure());
        }
        session.togglePlay();
        frame(0);
    }

    /** A paused seek to {@code tick}, landed. */
    void seek(long tick) {
        session.seekTo(tick);
        frame(0);
        for (int i = 0; i < 1_000_000 && (session.state() != PlaybackSession.State.WATCHING
                || session.ticks().catchingUp()); i++) {
            frame(1);
        }
        if (session.state() != PlaybackSession.State.WATCHING) {
            throw new AssertionError("not watching: " + session.state() + " " + session.lastFailure());
        }
        frame(0);
    }

    /** One frame: the frame hook, its ticks, the pause write, the render hook. */
    void frame(int ticks) {
        ops.elapsed = ticks;
        session.frameStart();
        for (int j = 0; j < ops.elapsed; j++) {
            tick();
        }
        ops.paused = false;
        session.afterPauseWrite();
        RewindPlayback.onRenderWorld(ops.partial);
    }

    /**
     * Items that came without a speed or lay inside a block: vanilla sends them off a random way, so where they end up
     * is chance until the server says where they are.
     */
    final Set<Entity> byChance = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());

    private void chance(int packetId, Cursor c) {
        c.varInt();
        Entity e = mc.theWorld.getEntityByID(c.varInt());
        if (!(e instanceof EntityItem)) {
            return;
        }
        if (packetId == 0x0E) {
            c.skip(15);
            if (c.i32() == 0) {
                byChance.add(e);
            }
        } else if (e.motionX == 0 && e.motionZ == 0 && e.getDistanceSq(e.serverPosX / 32.0, e.serverPosY / 32.0,
                e.serverPosZ / 32.0) < 0.01) {
            byChance.remove(e);
        }
    }

    /** {@code Minecraft.runTick}'s GUI and world parts, in vanilla's order. */
    private void tick() {
        long t0 = System.nanoTime();
        session.tickHead();
        long t1 = System.nanoTime();
        if (!ops.paused) {
            mc.ingameGUI.updateTick();
            if (mc.theWorld != null) {
                mc.theWorld.updateEntities();
                for (Entity e : mc.theWorld.loadedEntityList) {
                    if (e instanceof EntityItem && e.noClip) {
                        byChance.add(e);
                    }
                }
                mc.theWorld.tick();
            }
        }
        long t2 = System.nanoTime();
        session.tickEnd();
        feedNanos += t1 - t0;
        tickNanos += t2 - t1;
    }

    // ------------------------------------------------------------------ reflection

    @SuppressWarnings("unchecked")
    static <T> T allocate(Class<T> type) {
        try {
            return (T) RecordedScreensTest.allocate(type);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static Object get(Class<?> owner, Object target, String field) {
        try {
            Field f = owner.getDeclaredField(field);
            f.setAccessible(true);
            return f.get(target);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static void set(Class<?> owner, Object target, String field, Object value) {
        try {
            Field f = owner.getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
