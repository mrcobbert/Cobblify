package com.bedwarsqol;

import com.bedwarsqol.bedwars.GeneratorTracker;
import com.bedwarsqol.command.BedwarsQolCommand;
import com.bedwarsqol.command.ChatGlobalCommand;
import com.bedwarsqol.command.ChatPartyCommand;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.config.SettingsManager;
import com.bedwarsqol.event.EventPriority;
import com.bedwarsqol.feature.AutoGg;
import com.bedwarsqol.feature.CameraRules;
import com.bedwarsqol.feature.ToggleSprint;
import com.bedwarsqol.feature.BlockOverlayRenderer;
import com.bedwarsqol.feature.ChatNameTags;
import com.bedwarsqol.feature.ChatNotifications;
import com.bedwarsqol.feature.ChatRelay;
import com.bedwarsqol.feature.ClutchPractice;
import com.bedwarsqol.feature.CombatFeedback;
import com.bedwarsqol.feature.DiagLog;
import com.bedwarsqol.feature.GameRosterChat;
import com.bedwarsqol.feature.HeightLimitWatch;
import com.bedwarsqol.feature.IncSender;
import com.bedwarsqol.feature.LobbyChatWatch;
import com.bedwarsqol.feature.NametagStats;
import com.bedwarsqol.feature.NickUtils;
import com.bedwarsqol.feature.OutgoingChat;
import com.bedwarsqol.feature.PartyJoinAlert;
import com.bedwarsqol.feature.PartyRosterWatch;
import com.bedwarsqol.feature.PauseKeyHandler;
import com.bedwarsqol.feature.QueueAlert;
import com.bedwarsqol.feature.SessionStatsWatch;
import com.bedwarsqol.feature.SettingsKeyHandler;
import com.bedwarsqol.feature.SplitWatch;
import com.bedwarsqol.feature.SweatReport;
import com.bedwarsqol.feature.TeamUpgradesWatch;
import com.bedwarsqol.feature.TntFuseDisplay;
import com.bedwarsqol.feature.UrchinAlert;
import com.bedwarsqol.feature.practice.PracticeKey;
import com.bedwarsqol.game.DuelsGame;
import com.bedwarsqol.hud.BedwarsHudRenderer;
import com.bedwarsqol.ornithe.ClientCommands;
import com.bedwarsqol.ornithe.ModEvents;
import com.bedwarsqol.stats.BedwarsModeDetector;
import com.bedwarsqol.stats.GameSessionTracker;
import com.bedwarsqol.stats.HypixelLocationWatch;
import net.minecraft.client.settings.KeyBinding;
import net.ornithemc.osl.entrypoints.api.client.ClientModInitializer;
import net.ornithemc.osl.keybinds.api.KeybindEvents;
import net.ornithemc.osl.keybinds.api.KeybindRegistry;
import net.ornithemc.osl.lifecycle.api.client.MinecraftClientEvents;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Keyboard;

import java.io.InputStream;
import java.util.Properties;

/**
 * The mod's entry point, on OSL events:
 * <ul>
 *   <li>{@code KeybindEvents.REGISTER_KEYBINDS} (inside {@code GameSettings}' constructor, before
 *       options.txt loads) loads the config and registers the vanilla key bindings, so they persist
 *       in options.txt;</li>
 *   <li>{@code MinecraftClientEvents.READY} (end of {@code Minecraft.startGame}) registers every
 *       feature on {@link ModEvents} and the client command, then logs the ready line;</li>
 *   <li>{@code MinecraftClientEvents.TICK_END} (end of {@code runTick})
 *       feeds {@link ModEvents#CLIENT_TICK}.</li>
 * </ul>
 * Listener order and priorities are set in {@code onReady}.
 */
public class BedwarsQol implements ClientModInitializer {

    public static final String MODID = "bedwarsqol";
    public static final String NAME = "Cobblify";
    public static final String VERSION = readVersion();

    private static final Logger LOGGER = LogManager.getLogger("Cobblify");
    /** The CONTRACT ready line the launcher waits for in latest.log. */
    static final String READY_LINE = "Cobblify ready (ornithe)";

    public static ClientSettings config;
    public static KeyBinding settingsKeyBinding;
    /** Rebindable key (default unbound) that opens the vanilla pause menu — see {@link com.bedwarsqol.feature.PauseKeyHandler}. */
    public static KeyBinding pauseKeyBinding;
    /** Rebindable key (default unbound) that sends /pc INC — see {@link com.bedwarsqol.feature.IncSender}. */
    public static KeyBinding incKeyBinding;
    /** Hold to zoom (default C; options.txt {@code key_Zoom}) — see {@link com.bedwarsqol.feature.CameraOptions}. */
    public static KeyBinding zoomKeyBinding;
    /** Press to toggle sprint (default G; options.txt {@code key_Toggle Sprint}) — see {@link com.bedwarsqol.feature.ToggleSprint}. */
    public static KeyBinding toggleSprintKeyBinding;
    /** Press to toggle Fullbright (unbound; options.txt {@code key_Toggle Fullbright}) — see {@link com.bedwarsqol.feature.Fullbright}. */
    public static KeyBinding fullbrightKeyBinding;
    /** Practice dummy: place, move or remove it (default V; options.txt {@code key_Place Practice Dummy}) — see {@link PracticeKey}. */
    public static KeyBinding practiceKeyBinding;

    @Override
    public void initClient() {
        KeybindEvents.REGISTER_KEYBINDS.register(BedwarsQol::registerKeybinds);
        MinecraftClientEvents.READY.register(mc -> onReady());
        MinecraftClientEvents.TICK_END.register(mc -> ModEvents.post(ModEvents.CLIENT_TICK, mc));
    }

    private static void loadConfig() {
        if (config != null) return;
        config = SettingsManager.load();
        DiagLog.init("Cobblify v" + VERSION + " (ornithe)");
    }

    private static void registerKeybinds() {
        loadConfig();
        settingsKeyBinding = KeybindRegistry.register(
                new KeyBinding("Open Cobblify Settings", config.settingsKeyCode, "Cobblify"));
        pauseKeyBinding = KeybindRegistry.register(new KeyBinding("Open Game Menu", Keyboard.KEY_NONE, "Cobblify"));
        incKeyBinding = KeybindRegistry.register(new KeyBinding("Send /pc INC", Keyboard.KEY_NONE, "Cobblify"));
        zoomKeyBinding = KeybindRegistry.register(
                new KeyBinding(CameraRules.ZOOM_KEY_NAME, CameraRules.DEFAULT_ZOOM_KEY, "Cobblify"));
        toggleSprintKeyBinding = KeybindRegistry.register(new KeyBinding(
                com.bedwarsqol.feature.SprintRules.TOGGLE_SPRINT_KEY_NAME,
                com.bedwarsqol.feature.SprintRules.DEFAULT_TOGGLE_SPRINT_KEY, "Cobblify"));
        fullbrightKeyBinding = KeybindRegistry.register(new KeyBinding(
                com.bedwarsqol.feature.FullbrightRules.TOGGLE_KEY_NAME, Keyboard.KEY_NONE, "Cobblify"));
        practiceKeyBinding = KeybindRegistry.register(new KeyBinding("Place Practice Dummy", Keyboard.KEY_V, "Cobblify"));
        for (KeyBinding key : com.bedwarsqol.spotify.Spotify.KEYS) KeybindRegistry.register(key);
    }

    private static void onReady() {
        loadConfig();
        ClientCommands.register(new BedwarsQolCommand());
        // Cobblify Chat: /cp and /cg are client commands, so they never reach the server.
        ClientCommands.register(new ChatPartyCommand());
        ClientCommands.register(new ChatGlobalCommand());

        // Registration order is dispatch order within a priority. Only GameRosterChat,
        // SessionStatsWatch and TeamUpgradesWatch listen to chat at HIGHEST with receiveCanceled,
        // so no other listener can hide a line from them; the read-only Duels probe joins them
        // there, so it logs each line before a lower-priority listener can edit it.
        SettingsKeyHandler settingsKey = new SettingsKeyHandler(settingsKeyBinding);
        ModEvents.CLIENT_TICK.register(mc -> settingsKey.onClientTick());
        PauseKeyHandler pauseKey = new PauseKeyHandler(pauseKeyBinding);
        ModEvents.CLIENT_TICK.register(mc -> pauseKey.onClientTick());
        ToggleSprint toggleSprint = new ToggleSprint(toggleSprintKeyBinding);
        ModEvents.CLIENT_TICK.register(mc -> toggleSprint.onClientTick());
        ModEvents.CLIENT_TICK.register(mc -> com.bedwarsqol.feature.Fullbright.onClientTick(fullbrightKeyBinding));
        IncSender incSender = new IncSender(incKeyBinding);
        ModEvents.CLIENT_TICK.register(mc -> incSender.onKeyInput());
        PracticeKey practiceKey = new PracticeKey(practiceKeyBinding);
        ModEvents.CLIENT_TICK.register(mc -> practiceKey.onClientTick());
        ChatNotifications chatNotifications = new ChatNotifications();
        ModEvents.CHAT.register(chatNotifications::onChat);
        ModEvents.CLIENT_TICK.register(mc -> chatNotifications.onClientTick());
        BedwarsHudRenderer hud = new BedwarsHudRenderer();
        ModEvents.HUD_TEXT.register(partialTicks -> hud.onRenderText());
        ModEvents.HUD_POST.register(partialTicks -> hud.onRenderPost());
        ModEvents.MOUSE.register(hud::onMouse);
        NametagStats nametagStats = new NametagStats();
        ModEvents.NAMETAG_POST.register(nametagStats::onRenderNameTag);
        BedwarsModeDetector modeDetector = new BedwarsModeDetector();
        ModEvents.CLIENT_TICK.register(mc -> modeDetector.onClientTick());
        ModEvents.WORLD_LOAD.register(world -> modeDetector.onWorldLoad());
        OutgoingChat outgoing = OutgoingChat.get();
        ModEvents.CLIENT_TICK.register(mc -> outgoing.onClientTick());
        ModEvents.WORLD_LOAD.register(world -> outgoing.onWorldLoad());
        ModEvents.SERVER_CONNECT.register(outgoing::onServerConnect);
        ModEvents.CHAT.register(outgoing::onChat);
        SweatReport sweatReport = new SweatReport();
        ModEvents.WORLD_LOAD.register(world -> sweatReport.onWorldLoad());
        ModEvents.CLIENT_TICK.register(mc -> sweatReport.onClientTick());
        AutoGg autoGg = new AutoGg();
        ModEvents.WORLD_LOAD.register(world -> autoGg.onWorldLoad());
        ModEvents.CHAT.register(autoGg::onChat);
        ModEvents.CLIENT_TICK.register(mc -> autoGg.onClientTick());
        PartyJoinAlert partyJoinAlert = new PartyJoinAlert();
        ModEvents.WORLD_LOAD.register(world -> partyJoinAlert.onWorldLoad());
        ModEvents.CHAT.register(partyJoinAlert::onChat);
        ModEvents.CLIENT_TICK.register(mc -> partyJoinAlert.onClientTick());
        SplitWatch split = new SplitWatch();
        ModEvents.WORLD_LOAD.register(world -> split.onWorldLoad());
        ModEvents.CHAT.register(split::onChat);
        ModEvents.CLIENT_TICK.register(mc -> split.onClientTick());
        ModEvents.WORLD_LAST.register(split::onRenderWorldLast);
        ModEvents.HUD_TEXT.register(partialTicks -> split.onRenderHud());
        GameRosterChat rosterChat = new GameRosterChat();
        ModEvents.CHAT.register(EventPriority.HIGHEST, true, rosterChat::onChat);
        NickUtils nickUtils = new NickUtils();
        ModEvents.WORLD_LOAD.register(world -> nickUtils.onWorldLoad());
        ModEvents.CLIENT_TICK.register(mc -> nickUtils.onClientTick());
        ChatNameTags chatNameTags = new ChatNameTags();
        ModEvents.WORLD_LOAD.register(world -> chatNameTags.onWorldLoad());
        ModEvents.CHAT.register(chatNameTags::onChat);
        ModEvents.CLIENT_TICK.register(mc -> chatNameTags.onClientTick());
        GeneratorTracker generators = new GeneratorTracker();
        ModEvents.CLIENT_TICK.register(mc -> generators.onClientTick());
        ModEvents.WORLD_LOAD.register(world -> generators.onWorldLoad());
        ModEvents.CHAT.register(generators::onChat);
        BlockOverlayRenderer blockOverlay = new BlockOverlayRenderer();
        ModEvents.BLOCK_HIGHLIGHT.register(blockOverlay::onDrawBlockHighlight);
        TntFuseDisplay tntFuse = new TntFuseDisplay();
        ModEvents.HUD_TEXT.register(partialTicks -> tntFuse.onRenderText());
        CombatFeedback feedback = new CombatFeedback();
        ModEvents.WORLD_LOAD.register(world -> feedback.onWorldLoad());
        ModEvents.ATTACK.register(feedback::onAttack);
        ModEvents.CLIENT_TICK.register(feedback::onClientTick);
        ModEvents.HUD_TEXT.register(partialTicks -> feedback.onRenderHud());
        ModEvents.WORLD_LAST.register(partialTicks -> feedback.onRenderWorldLast());
        // Duels' phase for this tick, ahead of the tick readers of Games.inMatch() below (the session tracker, the
        // Urchin alert). It reads the place through HypixelLocationWatch.place(world), which checks the world itself,
        // so it need not follow the location watch's own tick further down.
        ModEvents.CLIENT_TICK.register(DuelsGame.INSTANCE::onClientTick);
        GameSessionTracker sessionTracker = new GameSessionTracker();
        ModEvents.CLIENT_TICK.register(mc -> sessionTracker.onClientTick());
        UrchinAlert urchinAlert = new UrchinAlert();
        ModEvents.CLIENT_TICK.register(mc -> urchinAlert.onClientTick());
        QueueAlert queueAlert = new QueueAlert();
        ModEvents.CHAT.register(queueAlert::onChat);
        LobbyChatWatch lobbyChatWatch = new LobbyChatWatch();
        ModEvents.CHAT.register(lobbyChatWatch::onChat);
        SessionStatsWatch sessionStats = new SessionStatsWatch();
        ModEvents.CHAT.register(EventPriority.HIGHEST, true, sessionStats::onChat);
        ModEvents.CLIENT_TICK.register(mc -> sessionStats.onClientTick());
        // The one Hypixel location reader: registered just ahead of Height Limit, so its tap sits where Height
        // Limit's payload read sat, and Height Limit gets each location through LOCATION in the same task.
        ModEvents.SERVER_CONNECT.register(HypixelLocationWatch::onServerConnect);
        ModEvents.CLIENT_TICK.register(mc -> HypixelLocationWatch.onClientTick(mc == null ? null : mc.theWorld));
        HeightLimitWatch heightLimit = new HeightLimitWatch();
        ModEvents.SERVER_CONNECT.register(heightLimit::onServerConnect);
        ModEvents.LOCATION.register(heightLimit::onLocation);
        ModEvents.CHAT.register(heightLimit::onChat);
        ModEvents.CLIENT_TICK.register(mc -> heightLimit.onClientTick());
        PartyRosterWatch partyRoster = new PartyRosterWatch();
        ModEvents.SERVER_CONNECT.register(partyRoster::onServerConnect);
        ModEvents.CHAT.register(partyRoster::onChat);
        ModEvents.CLIENT_TICK.register(mc -> partyRoster.onClientTick());
        // Cobblify Chat: sign-in, the relay socket, the party feed and the lines.
        ChatRelay chatRelay = ChatRelay.get();
        ModEvents.SERVER_CONNECT.register(chatRelay::onServerConnect);
        ModEvents.CLIENT_TICK.register(mc -> chatRelay.onClientTick());
        // Ping HUD: a gentle status ping to the game connection's server while the Ping HUD is on screen.
        ModEvents.CLIENT_TICK.register(mc -> com.bedwarsqol.feature.PingProbe.onClientTick());
        TeamUpgradesWatch teamUpgrades = new TeamUpgradesWatch();
        ModEvents.SERVER_CONNECT.register(teamUpgrades::onServerConnect);
        ModEvents.WORLD_LOAD.register(world -> teamUpgrades.onWorldLoad());
        ModEvents.CHAT.register(EventPriority.HIGHEST, true, teamUpgrades::onChat);
        ModEvents.CLIENT_TICK.register(mc -> teamUpgrades.onClientTick());
        // Spotify: the song in the Spotify app, through a helper program that runs only while the module is on.
        ModEvents.CLIENT_TICK.register(com.bedwarsqol.spotify.Spotify.get()::onClientTick);
        // Rewind: records games (capture handler, self track, carry-over, markers, flash).
        com.bedwarsqol.rewind.Rewind.register(VERSION);
        // Rewind playback (watching a recording): its screens, cameras and failure gallery.
        wireRewindPlayback();
        // Clutch Practice's server-side hooks are called by its own mixins (EntityPlayerMixin,
        // ItemInWorldManagerMixin); they act only once it is enabled here.
        ClutchPractice.enable();

        LOGGER.info(READY_LINE);
    }

    /**
     * Rewind playback's screens, cameras, failure gallery and playback parts. The parts' order matters:
     * the puppet's own sounds before the derived footsteps (StepSoundPart registers PuppetSounds first), the recorded
     * screens (the camera's window holder) before the container writes, the v2 hand before another player's hand is
     * put over it, and the ridden view's tab entry (their skin and arm) before the recorded identity's. Registering
     * twice adds nothing.
     */
    public static void wireRewindPlayback() {
        com.bedwarsqol.rewind.watch.RewindViewerScreen.register();
        com.bedwarsqol.rewind.watch.ViewerCameraControls.set(com.bedwarsqol.rewind.watch.CameraController.controls());
        com.bedwarsqol.rewind.watch.RewindPlayback.setFailureGallery(
                () -> com.bedwarsqol.rewind.watch.RewindGalleryScreen.fromTitle(new net.minecraft.client.gui.GuiMainMenu()));
        com.bedwarsqol.rewind.watch.CameraStatePart.register();
        com.bedwarsqol.rewind.watch.StepSoundPart.register();
        com.bedwarsqol.rewind.watch.RecordedScreens.register();
        com.bedwarsqol.rewind.watch.DigPart.register();
        com.bedwarsqol.rewind.watch.BlockPart.register();
        com.bedwarsqol.rewind.watch.SoundPart.register();
        com.bedwarsqol.rewind.watch.ContainerPart.register();
        com.bedwarsqol.rewind.watch.ViewPart.register();
        com.bedwarsqol.rewind.watch.FovPart.register();
        com.bedwarsqol.rewind.watch.HandV2Part.register();
        com.bedwarsqol.rewind.watch.RiddenView.register();
        com.bedwarsqol.rewind.watch.Identity.register();
        com.bedwarsqol.rewind.watch.HudPlayback.register();
    }

    /** The mod version, filled into com/bedwarsqol/version.properties by the build. */
    private static String readVersion() {
        try (InputStream in = BedwarsQol.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String version = props.getProperty("version");
                if (version != null && !version.isEmpty() && !version.contains("$")) return version;
            }
        } catch (Exception ignored) {
            // fall through
        }
        return "unknown";
    }
}
