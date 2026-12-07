package com.bedwarsqol.feature;

import com.bedwarsqol.mixin.NetworkManagerAccessor;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.ornithe.ServerConnectEvent;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.bedwarsqol.stats.HypixelContext;
import com.bedwarsqol.stats.MojangNameResolver;
import com.bedwarsqol.stats.StatsCache;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.client.C17PacketCustomPayload;
import net.minecraft.network.play.server.S3FPacketCustomPayload;
import net.minecraft.util.EnumChatFormatting;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Ornithe adapter for the Hypixel Mod API party roster ({@code hypixel:party_info} v2): it asks Hypixel who is in
 * our party and keeps the answer in {@link PartyRoster}, with names from {@link PartyNames}. The rules live in
 * common ({@link HypixelPartyCodec}, {@link PartyRefreshPolicy}, {@link PartyChatSignals}, {@link PartyNames},
 * {@link PartyRoster}); this class only feeds them.
 *
 * <ul>
 *   <li>A netty handler of its own ahead of the vanilla packet handler (as
 *       {@link com.bedwarsqol.stats.HypixelLocationWatch}) copies the
 *       {@code hypixel:hello}, {@code hyevent:location} and {@code hypixel:party_info} payloads to the client
 *       thread, each with the ticket of the moment it was read. Every party_info reply is decoded, including replies
 *       another mod asked for.</li>
 *   <li>The roster, the connection's names and the policy are reset on the client thread on connect and when the
 *       connection closes, never from the tick: the net handler is null between login and JoinGame and Hypixel's
 *       hello can arrive in that window.</li>
 *   <li>The only thing it ever sends is {@code C17PacketCustomPayload("hypixel:party_info", varint 2)}, after
 *       hello, on Hypixel, with the channel open, and never while a Rewind recording plays. It never sends
 *       {@code hypixel:register} ({@link com.bedwarsqol.stats.HypixelLocationWatch} already subscribes to
 *       location) and never chat.</li>
 *   <li>Members no source can name are looked up by UUID on one daemon thread through
 *       {@link MojangNameResolver#nameOf} (under a playback permit), only when {@link PartyNames#shouldLookup}
 *       says so; results only fill PartyNames' concurrent maps, nothing calls back.</li>
 *   <li>Consumers: it is the overlay's {@link LobbyExport.RosterSource}, {@link PartyJoinAlert} reads
 *       {@link #roster()}'s partymates, and each good reply tells {@link OutgoingChat#onRoster} (which can only
 *       restore {@code /pc}).</li>
 * </ul>
 *
 * <p>{@link DiagLog} gets counts, ids and kinds only, never a name or a UUID.
 */
public final class PartyRosterWatch {

    private static final String HANDLER_NAME = "cobblify_party_roster";
    /** Ticks between tab-list reads (and lookup passes) while no reply is new. */
    private static final int SCAN_INTERVAL = 10;
    /** Members whose stats are fetched, per connection (each re-fetched every {@link #REFETCH_MS}). */
    private static final int MAX_FETCHES_PER_CONNECTION = 8;
    /** Re-fetch a member's stats this long after the last fetch, before the 15 min cache entry expires. */
    private static final long REFETCH_MS = 10L * 60 * 1000;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private static final PartyNames NAMES = new PartyNames();
    private static final PartyRoster ROSTER = new PartyRoster(NAMES);
    private static final PartyRefreshPolicy POLICY = new PartyRefreshPolicy();

    /** Bumped on each connect (netty thread); a tap only acts for the connection it was installed on. */
    private static final AtomicInteger CONNECTION = new AtomicInteger();

    private static final ExecutorService LOOKUPS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "cobblify-party-names");
        t.setDaemon(true);
        return t;
    });

    // Client-thread state for the current connection.
    private static boolean replyArrived;
    private static int scanTicks;
    /** When each member's stats were last fetched on this connection ({@link #now()}). */
    private static final Map<UUID, Long> FETCHED = new HashMap<UUID, Long>();

    /**
     * Registration (once, from {@code BedwarsQol}): the overlay's "Your Party" reads this roster. The source runs
     * where {@code LobbySnapshot.capture} does, on the client tick, like every other roster read.
     */
    public PartyRosterWatch() {
        LobbyExport.setRosterSource(new LobbyExport.RosterSource() {
            public List<String> overlayNames(String self, boolean onHypixel, String context) {
                return ROSTER.overlayNames(self, onHypixel, context, now());
            }
        });
    }

    // ----- read access (client thread) -----

    /** The roster for this connection; read on the client thread with {@link #now()}. */
    public static PartyRoster roster() {
        return ROSTER;
    }

    /** The clock the roster runs on (monotonic milliseconds); pass it as {@code now} to the roster's readers. */
    public static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /**
     * Client thread: read our session and the tab list into {@link PartyNames} now, outside the
     * {@link #SCAN_INTERVAL} scan. {@link PartyJoinAlert} calls it right before it reads the partymates
     * of a burst that is closing, so a partymate whose tab entry arrived with the join lines is named.
     */
    public static void refreshTabNames() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        refreshSelf(mc);
        NetHandlerPlayClient net = mc.getNetHandler();
        if (net != null) NAMES.rememberTab(tabNames(net));
    }

    // ----- events -----

    /** Netty thread: reset for the new connection (on the client thread), then tap the pipeline. */
    public void onServerConnect(ServerConnectEvent event) {
        if (event == null || event.manager == null) return;
        final int connection = CONNECTION.incrementAndGet();
        // The connect-time ticket: queued ahead of the new connection's hello, so the reset runs first.
        final PlaybackGate.Ticket ticket = PlaybackGate.ticket();
        FeatureTasks.schedule(ticket, () -> resetConnection(connection));
        try {
            io.netty.channel.Channel channel = ((NetworkManagerAccessor) event.manager).bedwarsqol$getChannel();
            if (channel == null) return;
            if (channel.pipeline().get(HANDLER_NAME) != null) return;
            channel.pipeline().addBefore("packet_handler", HANDLER_NAME, new PacketTap(connection));
        } catch (RuntimeException e) {
            DiagLog.log("party: pipeline hook failed " + e.getClass().getSimpleName());
        }
    }

    /** A party membership or role line: ask again, and partymates are unknown until the reply. */
    public void onChat(ChatReceivedEvent event) {
        if (event == null || event.message == null || event.type == 2) return;
        if (PlaybackGate.muted()) return;
        String plain = EnumChatFormatting.getTextWithoutFormattingCodes(event.message.getUnformattedText());
        if (!PartyChatSignals.isMembershipChange(plain)) return;
        POLICY.onPartyChatSignal();
        ROSTER.markChanging();
    }

    public void onClientTick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        NetHandlerPlayClient net = mc.getNetHandler();
        long now = now();

        boolean channelOpen = net != null && net.getNetworkManager() != null
                && net.getNetworkManager().isChannelOpen();
        if (channelOpen && POLICY.tick(now, HypixelContext.isOnHypixel(), PlaybackGate.muted())) {
            sendRequest(net);
            ROSTER.onRequestSent(now);
        }

        if (!replyArrived && ++scanTicks < SCAN_INTERVAL) return;
        scanTicks = 0;
        replyArrived = false;
        refreshSelf(mc);
        if (net != null) NAMES.rememberTab(tabNames(net));
        if (ROSTER.fresh(now)) {
            startLookups(now);
            fetchMemberStats(now);
        }
    }

    // ----- client thread -----

    private static void resetConnection(int connection) {
        if (CONNECTION.get() != connection) return; // a later connection already took over
        ROSTER.reset();
        NAMES.resetConnection();
        POLICY.reset();
        replyArrived = false;
        scanTicks = 0;
        FETCHED.clear();
    }

    private static void onPayload(int connection, String channel, byte[] data) {
        if (CONNECTION.get() != connection) return;
        if (HypixelLocationCodec.HELLO_CHANNEL.equals(channel)) {
            POLICY.onHello();
        } else if (HypixelLocationCodec.LOCATION_CHANNEL.equals(channel)) {
            if (HypixelLocationCodec.decodeLocation(data) != null) POLICY.onLocation();
        } else if (HypixelPartyCodec.CHANNEL.equals(channel)) {
            HypixelPartyCodec.Reply reply = HypixelPartyCodec.decode(data);
            if (reply == null) return;
            long now = now();
            POLICY.onReply(reply, now);
            ROSTER.onReply(reply, now);
            replyArrived = true;
            if (reply.success) {
                OutgoingChat.get().onRoster(reply.inParty); // can restore /pc, never blocks it
                DiagLog.log("party: reply inParty=" + reply.inParty + " n=" + reply.members.size());
            } else {
                DiagLog.log("party: error id=" + reply.errorId + (POLICY.disabled() ? " (disabled)" : ""));
            }
        }
    }

    private static void sendRequest(NetHandlerPlayClient net) {
        PacketBuffer buf = new PacketBuffer(Unpooled.wrappedBuffer(HypixelPartyCodec.requestPayload()));
        net.addToSendQueue(new C17PacketCustomPayload(HypixelPartyCodec.CHANNEL, buf));
        DiagLog.log("party: sent");
    }

    private static void refreshSelf(Minecraft mc) {
        GameProfile profile = mc.getSession() == null ? null : mc.getSession().getProfile();
        if (profile == null) return;
        String name = profile.getName();
        if (name == null || name.isEmpty()) return;
        NAMES.setSelf(profile.getId(), name);
    }

    /** UUID to name for real (version 4) profiles in the tab list, as {@link LobbySnapshot} reads them. */
    private static Map<UUID, String> tabNames(NetHandlerPlayClient net) {
        Map<UUID, String> out = new HashMap<UUID, String>();
        for (NetworkPlayerInfo info : net.getPlayerInfoMap()) {
            if (info == null || info.getGameProfile() == null) continue;
            GameProfile gp = info.getGameProfile();
            String name = gp.getName();
            UUID id = gp.getId();
            if (name == null || id == null || id.version() != 4 || !NAME.matcher(name).matches()) continue;
            out.put(id, name);
        }
        return out;
    }

    /** One lookup per member no source names, as far as {@link PartyNames#shouldLookup} allows. */
    private static void startLookups(long now) {
        List<HypixelPartyCodec.Member> members = ROSTER.members();
        for (HypixelPartyCodec.Member m : members) {
            final UUID uuid = m.uuid;
            if (!NAMES.shouldLookup(uuid, now)) continue; // claims the lookup when true
            try {
                LOOKUPS.execute(() -> lookup(uuid));
            } catch (RuntimeException rejected) {
                NAMES.onLookupRefused(uuid);
            }
        }
    }

    /** Lookup thread: the result only goes into PartyNames. */
    private static void lookup(UUID uuid) {
        try {
            String name = MojangNameResolver.nameOf(uuid);
            if (name == null) {
                NAMES.onNoSuchProfile(uuid, now()); // 204/404: cached as absent, no backoff
                DiagLog.log("party: lookup kind=no-profile");
            } else {
                NAMES.onLookupResult(uuid, name, now());
            }
        } catch (PlaybackGate.PlaybackMutedException muted) {
            NAMES.onLookupRefused(uuid);
        } catch (Exception e) {
            NAMES.onLookupResult(uuid, null, now());
            DiagLog.log("party: lookup failed kind=" + e.getClass().getSimpleName());
        }
    }

    /**
     * Stats for each current roster member while in Bedwars: once when first named on this connection
     * (at most {@link #MAX_FETCHES_PER_CONNECTION} members), then again every {@link #REFETCH_MS}, so the
     * lobby's "Your Party" rows do not decay to LOADING when the cache entry expires. The re-fetch is
     * forced because the entry is still live at 10 min, and a plain call skips a live entry.
     */
    private static void fetchMemberStats(long now) {
        if (!HypixelContext.isInBedwars()) return;
        for (HypixelPartyCodec.Member m : ROSTER.members()) {
            Long last = FETCHED.get(m.uuid);
            if (last == null && FETCHED.size() >= MAX_FETCHES_PER_CONNECTION) continue;
            if (last != null && now - last < REFETCH_MS) continue;
            String name = NAMES.name(m.uuid, now);
            if (name == null || name.isEmpty()) continue;
            FETCHED.put(m.uuid, now);
            StatsCache.ensureFetchedByName(name, StatsCache.PRIORITY_TAB, last != null);
        }
    }

    // ----- netty tap -----

    /** Reads (never consumes) the Mod API payloads passing through the connection it was installed on. */
    private static final class PacketTap extends ChannelInboundHandlerAdapter {
        private final int connection;

        PacketTap(int connection) {
            this.connection = connection;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof S3FPacketCustomPayload) {
                try {
                    S3FPacketCustomPayload p = (S3FPacketCustomPayload) msg;
                    final String channel = p.getChannelName();
                    if (HypixelLocationCodec.HELLO_CHANNEL.equals(channel)
                            || HypixelLocationCodec.LOCATION_CHANNEL.equals(channel)
                            || HypixelPartyCodec.CHANNEL.equals(channel)) {
                        final byte[] data = copy(p.getBufferData());
                        final int conn = connection;
                        // The ticket of the moment the packet was read: a payload from before a Rewind
                        // recording started playing never reaches the client thread during or after it.
                        final PlaybackGate.Ticket ticket = PlaybackGate.ticket();
                        FeatureTasks.schedule(ticket, () -> onPayload(conn, channel, data));
                    }
                } catch (RuntimeException e) {
                    DiagLog.log("party: payload read failed " + e.getClass().getSimpleName());
                }
            }
            super.channelRead(ctx, msg);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            try {
                final int conn = connection;
                final PlaybackGate.Ticket ticket = PlaybackGate.ticket(); // when the connection closed
                FeatureTasks.schedule(ticket, () -> resetConnection(conn));
            } catch (RuntimeException e) {
                DiagLog.log("party: disconnect reset failed " + e.getClass().getSimpleName());
            }
            super.channelInactive(ctx);
        }

        private static byte[] copy(ByteBuf buf) {
            if (buf == null) return new byte[0];
            ByteBuf view = buf.duplicate(); // own reader index; the vanilla handler still sees the whole payload
            byte[] out = new byte[view.readableBytes()];
            view.readBytes(out);
            return out;
        }
    }
}
