package com.bedwarsqol.feature;

import com.bedwarsqol.rewind.ExtCodec;
import com.bedwarsqol.rewind.HandledRing;
import com.bedwarsqol.rewind.RewindFormat;
import com.bedwarsqol.rewind.watch.LoadedRecording;
import com.bedwarsqol.rewind.watch.NetCursor;
import com.bedwarsqol.rewind.watch.TickTable;
import com.bedwarsqol.rewind.watch.VanillaPacketDecoder;
import com.bedwarsqol.rewind.SelfTrackEncoder;
import net.minecraft.entity.DataWatcher;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S01PacketJoinGame;
import net.minecraft.network.play.server.S02PacketChat;
import net.minecraft.network.play.server.S07PacketRespawn;
import net.minecraft.network.play.server.S0CPacketSpawnPlayer;
import net.minecraft.network.play.server.S0EPacketSpawnObject;
import net.minecraft.network.play.server.S13PacketDestroyEntities;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.network.play.server.S1CPacketEntityMetadata;
import net.minecraft.network.play.server.S2BPacketChangeGameState;
import net.minecraft.network.play.server.S38PacketPlayerListItem;
import net.minecraft.network.play.server.S39PacketPlayerAbilities;
import net.minecraft.network.play.server.S3BPacketScoreboardObjective;
import net.minecraft.network.play.server.S3CPacketUpdateScore;
import net.minecraft.network.play.server.S3DPacketDisplayScoreboard;
import net.minecraft.network.play.server.S3EPacketTeams;
import net.minecraft.scoreboard.IScoreObjectiveCriteria;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.StringUtils;
import net.minecraft.world.WorldSettings;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Test-only: the client state Split reads, rebuilt from a Rewind recording (TASK A6, PLAN Phase 3).
 *
 * <ul>
 *   <li><b>Order.</b> Packets are applied in the order the client handled them: the start segment's headers before
 *       tick 0, then per tick k the NET records {@link com.bedwarsqol.rewind.watch.TickFeeder}'s
 *       {@code handledBefore} rule admits (TICK_HEAD handled counts; arrival time for Netty-thread packets). The
 *       feeder itself is not used because its policy drops S39 (abilities), which Split's learner reads.</li>
 *   <li><b>Scoreboard.</b> A real headless {@link Scoreboard}, with S3B/S3C/S3D/S3E applied exactly as
 *       {@code NetHandlerPlayClient} does (a throwing packet aborts, as vanilla's scheduled task does). A new world
 *       (S01, or S07 to another dimension) makes a new board on S01 and keeps it on S07, as vanilla.</li>
 *   <li><b>Entities.</b> Item entities (S0E type 2 with their S1C stack) and player entities (S0C, the S1C invisible
 *       flag), S13 destroy, S14-family relative moves and S18 teleports, at server positions (no client physics).</li>
 *   <li><b>Self.</b> Position and flags from the TRACK TICK end state of each tick; {@code allowFlying} from the game
 *       type (S01/S07/S2B reason 3) and S39; the name from the IDENTITY record.</li>
 * </ul>
 *
 * <p>Recordings are player data: nothing here prints a name.
 */
final class RecordingGameView {

    /** What the driver wants to hear about while packets apply. */
    interface Listener {
        /** A new client world (vanilla's {@code WorldClient} constructor). */
        void worldLoad();

        /** A chat packet as {@code NetHandlerPlayClient.handleChat} receives it. */
        void chat(IChatComponent message, byte type);

        /** A player entity spawned, turned visible/invisible, or was destroyed. */
        void player(PlayerEvent kind, UUID uuid, double x, double y, double z);

        /** An item entity got an iron or gold stack (once per entity). */
        void forgeItem(double x, double y, double z);
    }

    enum PlayerEvent { SPAWN, VISIBLE, INVISIBLE, DESTROY }

    static final class ItemEntity {
        double x, y, z;
        ItemStack stack;
        boolean forgeReported;
    }

    static final class Player {
        UUID uuid;
        double x, y, z;
        boolean invisible;
    }

    private final LoadedRecording rec;
    private final TickTable table;
    private final NetCursor cursor;
    private final Listener listener;
    private long ordinal;
    private int ordinalSegment = Integer.MIN_VALUE;
    private boolean ended;

    Scoreboard board;
    int worldId;
    int dimension;
    WorldSettings.GameType gameType = WorldSettings.GameType.NOT_SET;
    boolean allowFlying;
    final Map<Integer, ItemEntity> items = new HashMap<Integer, ItemEntity>();
    final Map<Integer, Player> players = new HashMap<Integer, Player>();
    /** Every tab-list name ever added, by profile id (dead players stay; this is only a lookup). */
    final Map<UUID, String> tabNames = new HashMap<UUID, String>();
    final String selfName;
    final SelfTrackEncoder.State self = new SelfTrackEncoder.State();
    boolean selfKnown;
    int decodeFailures;
    int handlerAborts;

    private RecordingGameView(LoadedRecording rec, Listener listener) {
        this.rec = rec;
        this.table = rec.timeline().ticks();
        this.cursor = rec.newCursor();
        this.listener = listener;
        String name = null;
        for (int i = 0; i < rec.ext().size(); i++) {
            if (rec.ext().tag(i) != RewindFormat.TAG_IDENTITY) continue;
            name = new ExtCodec.Identity().read(rec.ext().buffer(), rec.ext().offset(i), rec.ext().length(i)).name;
            break;
        }
        this.selfName = name;
    }

    /** Loads {@code cbr} (with its {@code .json} sidecar); null when it cannot be played. */
    static RecordingGameView open(File cbr, Listener listener) {
        String base = cbr.getName().substring(0, cbr.getName().length() - 4);
        LoadedRecording rec = LoadedRecording.load(cbr, new File(cbr.getParentFile(), base + ".json"));
        if (rec.problem() != null || rec.timeline() == null) return null;
        return new RecordingGameView(rec, listener);
    }

    LoadedRecording recording() {
        return rec;
    }

    TickTable table() {
        return table;
    }

    /** Ticks to run: the playback end tick. */
    long tickCount() {
        return rec.timeline().endTick();
    }

    /** Tick k's head time, in recording microseconds. */
    long timeUs(long k) {
        return table.timeOf(k);
    }

    /**
     * Applies the start segment's headers (before tick 0) and the NET records handled before tick {@code k}, then
     * loads tick k's end state of the recorded player. Ticks run from 0 in order.
     */
    void runTick(long k) {
        if (k == 0) {
            LoadedRecording.Segment start = rec.startSegment();
            for (byte[] p : start.header(RewindFormat.SOURCE_CLIENT_SNAPSHOT)) apply(p, 0, p.length);
            for (byte[] p : start.header(RewindFormat.SOURCE_CAPTURE_CARRY)) apply(p, 0, p.length);
        }
        long limit = table.timeOf(k);
        while (!ended && !cursor.atEnd() && handledBefore(k, limit)) {
            int id = cursor.packetId();
            int segment = cursor.segmentIndex();
            if (id == 0x40) {
                ended = true; // a recorded kick: nothing after it reached the client
                break;
            }
            apply(cursor.buffer(), cursor.offset(), cursor.length());
            if (HandledRing.clientHandled(id)) {
                if (segment != ordinalSegment) {
                    ordinalSegment = segment;
                    ordinal = 0;
                }
                ordinal++;
            }
            cursor.advance();
        }
        selfKnown = rec.selfTrack().tickState(table, k, self);
    }

    /** {@code TickFeeder.handledBefore}, verbatim in effect. */
    private boolean handledBefore(long k, long limit) {
        if (!table.orderKnown(k) || !HandledRing.clientHandled(cursor.packetId())) {
            return cursor.timeUs() <= limit;
        }
        int segment = cursor.segmentIndex();
        int head = table.segment(k);
        if (segment != head) return segment < head;
        long next = (segment == ordinalSegment ? ordinal : 0) + 1;
        return next <= table.handled(k);
    }

    boolean selfInvisible() {
        return (self.flags & RewindFormat.FLAG_INVISIBLE) != 0;
    }

    boolean isSelf(String name) {
        return name != null && selfName != null && name.equalsIgnoreCase(selfName);
    }

    /** {@code TeamColors.code}: the first colour code of the name as the board formats it, or 0. */
    char boardColour(String name) {
        if (name == null || name.isEmpty() || board == null) return 0;
        ScorePlayerTeam team = board.getPlayersTeam(name);
        if (team == null) return 0;
        return SplitRules.leadingColour(ScorePlayerTeam.formatPlayerName(team, name));
    }

    // ------------------------------------------------------------------ packets

    private void apply(byte[] buf, int off, int len) {
        int id = RewindFormat.packetId(buf, off, len);
        if (!wanted(id)) return;
        Packet<?> p;
        try {
            p = VanillaPacketDecoder.decode(buf, off, len);
        } catch (IOException e) {
            decodeFailures++;
            return;
        }
        try {
            handle(p, buf, off, len);
        } catch (RuntimeException e) {
            handlerAborts++; // vanilla's scheduled task logs and drops a throwing handler
        }
    }

    private static boolean wanted(int id) {
        switch (id) {
            case 0x01: case 0x02: case 0x07: case 0x0C: case 0x0E: case 0x13: case 0x14: case 0x15: case 0x16:
            case 0x17: case 0x18: case 0x1C: case 0x2B: case 0x38: case 0x39: case 0x3B: case 0x3C: case 0x3D:
            case 0x3E:
                return true;
            default:
                return false;
        }
    }

    private void handle(Packet<?> p, byte[] buf, int off, int len) {
        if (p instanceof S01PacketJoinGame) {
            S01PacketJoinGame j = (S01PacketJoinGame) p;
            newWorld(false);
            dimension = j.getDimension();
            setGameType(j.getGameType());
        } else if (p instanceof S07PacketRespawn) {
            S07PacketRespawn r = (S07PacketRespawn) p;
            if (r.getDimensionID() != dimension) {
                newWorld(true); // handleRespawn carries the scoreboard into the new WorldClient
                dimension = r.getDimensionID();
            }
            setGameType(r.getGameType());
        } else if (p instanceof S2BPacketChangeGameState) {
            S2BPacketChangeGameState g = (S2BPacketChangeGameState) p;
            if (g.getGameState() == 3) {
                setGameType(WorldSettings.GameType.getByID((int) Math.floor(g.m_19967854()))); // func_149137_d
            }
        } else if (p instanceof S39PacketPlayerAbilities) {
            allowFlying = ((S39PacketPlayerAbilities) p).isAllowFlying();
        } else if (p instanceof S02PacketChat) {
            S02PacketChat c = (S02PacketChat) p;
            listener.chat(c.getChatComponent(), c.getType());
        } else if (p instanceof S3BPacketScoreboardObjective) {
            objective((S3BPacketScoreboardObjective) p);
        } else if (p instanceof S3CPacketUpdateScore) {
            score((S3CPacketUpdateScore) p);
        } else if (p instanceof S3DPacketDisplayScoreboard) {
            display((S3DPacketDisplayScoreboard) p);
        } else if (p instanceof S3EPacketTeams) {
            teams((S3EPacketTeams) p);
        } else if (p instanceof S38PacketPlayerListItem) {
            S38PacketPlayerListItem t = (S38PacketPlayerListItem) p;
            if (t.getAction() == S38PacketPlayerListItem.Action.ADD_PLAYER) {
                for (S38PacketPlayerListItem.AddPlayerData d : t.getEntries()) {
                    tabNames.put(d.getProfile().getId(), d.getProfile().getName());
                }
            }
        } else if (p instanceof S0EPacketSpawnObject) {
            S0EPacketSpawnObject s = (S0EPacketSpawnObject) p;
            players.remove(s.getEntityID());
            if (s.getType() == 2) {
                ItemEntity it = new ItemEntity();
                it.x = s.getX() / 32.0;
                it.y = s.getY() / 32.0;
                it.z = s.getZ() / 32.0;
                items.put(s.getEntityID(), it);
            } else {
                items.remove(s.getEntityID());
            }
        } else if (p instanceof S0CPacketSpawnPlayer) {
            S0CPacketSpawnPlayer s = (S0CPacketSpawnPlayer) p;
            items.remove(s.getEntityID());
            Player pl = new Player();
            pl.uuid = s.getPlayer();
            pl.x = s.getX() / 32.0;
            pl.y = s.getY() / 32.0;
            pl.z = s.getZ() / 32.0;
            pl.invisible = invisible(s.m_25333006(), false); // func_148944_c, the spawn metadata
            players.put(s.getEntityID(), pl);
            listener.player(PlayerEvent.SPAWN, pl.uuid, pl.x, pl.y, pl.z);
        } else if (p instanceof S1CPacketEntityMetadata) {
            S1CPacketEntityMetadata m = (S1CPacketEntityMetadata) p;
            List<DataWatcher.WatchableObject> list = m.m_11915367(); // func_149376_c
            if (list == null) return;
            ItemEntity it = items.get(m.getEntityId());
            if (it != null) {
                for (DataWatcher.WatchableObject w : list) {
                    if (w.getDataValueId() == 10 && w.getObject() instanceof ItemStack) it.stack = (ItemStack) w.getObject();
                }
                if (!it.forgeReported && isForgeResource(it.stack)) {
                    it.forgeReported = true;
                    listener.forgeItem(it.x, it.y, it.z);
                }
            }
            Player pl = players.get(m.getEntityId());
            if (pl != null) {
                boolean inv = invisible(list, pl.invisible);
                if (inv != pl.invisible) {
                    pl.invisible = inv;
                    listener.player(inv ? PlayerEvent.INVISIBLE : PlayerEvent.VISIBLE, pl.uuid, pl.x, pl.y, pl.z);
                }
            }
        } else if (p instanceof S13PacketDestroyEntities) {
            for (int id : ((S13PacketDestroyEntities) p).getEntityIDs()) {
                items.remove(id);
                Player pl = players.remove(id);
                if (pl != null) listener.player(PlayerEvent.DESTROY, pl.uuid, pl.x, pl.y, pl.z);
            }
        } else if (p instanceof S14PacketEntity) {
            S14PacketEntity e = (S14PacketEntity) p;
            int id = entityIdAfterPacketId(buf, off, len); // the protected entityId field, read from the bytes
            double dx = e.m_97524296() / 32.0, dy = e.m_15313427() / 32.0, dz = e.m_63606362() / 32.0;
            move(id, dx, dy, dz, false);
        } else if (p instanceof S18PacketEntityTeleport) {
            S18PacketEntityTeleport t = (S18PacketEntityTeleport) p;
            move(t.getEntityId(), t.getX() / 32.0, t.getY() / 32.0, t.getZ() / 32.0, true);
        }
    }

    private void move(int id, double x, double y, double z, boolean absolute) {
        ItemEntity it = items.get(id);
        if (it != null) {
            if (absolute) {
                it.x = x; it.y = y; it.z = z;
            } else {
                it.x += x; it.y += y; it.z += z;
            }
        }
        Player pl = players.get(id);
        if (pl != null) {
            if (absolute) {
                pl.x = x; pl.y = y; pl.z = z;
            } else {
                pl.x += x; pl.y += y; pl.z += z;
            }
        }
    }

    /** {@code SplitWatch.isForgeResource}: an iron or gold ingot. */
    static boolean isForgeResource(ItemStack stack) {
        if (stack == null) return false;
        net.minecraft.item.Item item = stack.getItem();
        return item == Items.iron_ingot || item == Items.gold_ingot;
    }

    private static boolean invisible(List<DataWatcher.WatchableObject> list, boolean was) {
        if (list == null) return was;
        for (DataWatcher.WatchableObject w : list) {
            if (w.getDataValueId() == 0 && w.getObject() instanceof Byte) return (((Byte) w.getObject()) & 0x20) != 0;
        }
        return was;
    }

    private static int entityIdAfterPacketId(byte[] buf, int off, int len) {
        int i = off;
        while ((buf[i] & 0x80) != 0) i++; // skip the packet id varint
        i++;
        int v = 0;
        for (int shift = 0; i < off + len; shift += 7) {
            int b = buf[i++];
            v |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
        }
        return v;
    }

    private void newWorld(boolean keepBoard) {
        if (!keepBoard || board == null) board = new Scoreboard();
        items.clear();
        players.clear();
        worldId++;
        listener.worldLoad();
    }

    /** {@code GameType.configurePlayerCapabilities}: creative and spectator may fly. */
    private void setGameType(WorldSettings.GameType type) {
        gameType = type;
        allowFlying = type == WorldSettings.GameType.CREATIVE || type == WorldSettings.GameType.SPECTATOR;
    }

    // NetHandlerPlayClient.handleScoreboardObjective
    private void objective(S3BPacketScoreboardObjective p) {
        int mode = p.m_79068709(); // func_149338_e
        String name = p.m_38625501(); // func_149339_c
        if (mode == 0) {
            ScoreObjective o = board.addScoreObjective(name, IScoreObjectiveCriteria.DUMMY);
            o.setDisplayName(p.m_09779729()); // func_149337_d
            o.setRenderType(p.m_06441019()); // func_179817_d
        } else {
            ScoreObjective o = board.getObjective(name);
            if (mode == 1) {
                board.removeObjective(o);
            } else if (mode == 2) {
                o.setDisplayName(p.m_09779729());
                o.setRenderType(p.m_06441019());
            }
        }
    }

    // NetHandlerPlayClient.handleUpdateScore
    private void score(S3CPacketUpdateScore p) {
        ScoreObjective o = board.getObjective(p.getObjectiveName());
        if (p.getScoreAction() == S3CPacketUpdateScore.Action.CHANGE) {
            Score s = board.getValueFromObjective(p.getPlayerName(), o);
            s.setScorePoints(p.getScoreValue());
        } else if (p.getScoreAction() == S3CPacketUpdateScore.Action.REMOVE) {
            if (StringUtils.isNullOrEmpty(p.getObjectiveName())) {
                board.removeObjectiveFromEntity(p.getPlayerName(), null);
            } else if (o != null) {
                board.removeObjectiveFromEntity(p.getPlayerName(), o);
            }
        }
    }

    // NetHandlerPlayClient.handleDisplayScoreboard
    private void display(S3DPacketDisplayScoreboard p) {
        String name = p.m_53803693(); // func_149370_d
        int slot = p.m_59006003(); // func_149371_c
        if (name.length() == 0) {
            board.setObjectiveInDisplaySlot(slot, null);
        } else {
            board.setObjectiveInDisplaySlot(slot, board.getObjective(name));
        }
    }

    // NetHandlerPlayClient.handleTeams
    private void teams(S3EPacketTeams p) {
        ScorePlayerTeam team = p.getAction() == 0 ? board.createTeam(p.getName()) : board.getTeam(p.getName());
        if (p.getAction() == 0 || p.getAction() == 2) {
            team.setTeamName(p.getDisplayName());
            team.setNamePrefix(p.getPrefix());
            team.setNameSuffix(p.getSuffix());
            team.setChatFormat(EnumChatFormatting.m_56077948(p.getColor())); // func_175744_a
            team.m_71800778(p.getFriendlyFlags()); // func_98298_a
            Team.EnumVisible v = Team.EnumVisible.m_55154997(p.getNameTagVisibility()); // func_178824_a
            if (v != null) team.setNameTagVisibility(v);
        }
        if (p.getAction() == 0 || p.getAction() == 3) {
            for (String s : p.getPlayers()) board.addPlayerToTeam(s, p.getName());
        }
        if (p.getAction() == 4) {
            for (String s : p.getPlayers()) board.removePlayerFromTeam(s, team);
        }
        if (p.getAction() == 1) board.removeTeam(team);
    }
}
