package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.chat.ChatAdminArgs;
import com.bedwarsqol.feature.chat.ChatChannelLock;
import com.bedwarsqol.feature.chat.ChatLifecycle;
import com.bedwarsqol.feature.chat.ChatLineBuffer;
import com.bedwarsqol.feature.chat.ChatLines;
import com.bedwarsqol.feature.chat.ChatPartyFeed;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.ChatSendTracker;
import com.bedwarsqol.feature.chat.ChatUrl;
import com.bedwarsqol.feature.chat.MojangKeys;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.ornithe.ServerConnectEvent;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.bedwarsqol.stats.ChatAuthClient;
import com.bedwarsqol.stats.HypixelContext;
import com.bedwarsqol.stats.MojangKeyClient;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentText;

import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Cobblify Chat's owner on the client thread (TASK C5-C8; PLAN 2026-12-01 "ChatRelay", Amendments 5, 6, 8, 11, 19,
 * 26, 29). The rules are common ({@link ChatLifecycle}, {@link ChatSendTracker}, {@link ChatPartyFeed},
 * {@link ChatProtocol}, {@link ChatLines}, {@link ChatAdminArgs}, {@link ChatAuthClient}); this class feeds them and
 * performs what they decide.
 *
 * <ul>
 *   <li>Each client tick: the socket's end (or open) and the sign-in result are polled and reported to the
 *       lifecycle, then {@link ChatLifecycle#tick} runs on the monotonic clock and its action is performed. "On
 *       Hypixel" is the Hypixel server data plus an open play connection ({@link #onHypixel}). The socket opens on
 *       the chat thread, host name lookup included, so a slow resolver never stalls this thread. Polling, not callbacks, so an outcome that happens while a recording plays (when the
 *       tick does not run and queued work is dropped) is still seen afterwards.</li>
 *   <li>AUTH: on one daemon thread, {@link ChatAuthClient#authenticate} with {@link MojangKeyClient}'s prover: the
 *       player's Mojang chat certificate (cached in {@link #certificates} per session UUID until Mojang's
 *       {@code refreshedAfter}, dropped when the relay refuses the key), the signed profile, and a signature over the
 *       relay's nonce (TASK 2026-12-02; PLAN rev 2 Amendments 6, 8). The session's access token is read only for the
 *       certificate request, its one destination. The attempt is dropped if the server connection changed or the
 *       world went away around the proof.</li>
 *   <li>CONNECT / DISCONNECT: a {@link ChatSocket} tagged with the lifecycle's generation. On open: {@code hello}
 *       with the party list ({@link ChatPartyFeed}, from {@link PartyRosterWatch#roster()}) and the Global setting;
 *       then {@code party} when the list changes and {@code global} when the setting does. Party Chat off sends an
 *       empty list.</li>
 *   <li>Frames reach this thread through {@link FeatureTasks#schedule} with the ticket of their arrival, so nothing
 *       from before a Rewind recording prints during or after it. A message prints only on a channel that is on.</li>
 *   <li>Lines print as plain text components, marked as the mod's ({@link ModChat#mark}), with no click events; with
 *       no player yet they wait in a {@link ChatLineBuffer}.</li>
 * </ul>
 * {@link DiagLog} gets states, close codes, statuses, outcomes, the relay's refusal code and the key self-check's
 * {@code ok|failed} stages only: never a name, UUID, ticket, key or text.
 */
public final class ChatRelay {

    private static final ChatRelay INSTANCE = new ChatRelay(ChatRelay::monotonic);
    private static final ClientSettings DEFAULTS = new ClientSettings();

    /** The sign-in thread: one attempt at a time (the lifecycle allows only one). */
    private static final ExecutorService AUTH = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "cobblify-chat-auth");
        t.setDaemon(true);
        return t;
    });

    /** Mojang's certificate and profile requests (fixed hosts). */
    private static final MojangKeyClient MOJANG = new MojangKeyClient();

    public static ChatRelay get() {
        return INSTANCE;
    }

    // Written on the netty thread (connect) or the client thread, read by the sign-in thread.
    private final AtomicInteger connection = new AtomicInteger();
    private volatile long connectedAt = -1;
    private volatile boolean inWorld;
    private final AtomicReference<ChatAuthClient.Result> authResult = new AtomicReference<ChatAuthClient.Result>();
    /**
     * The generation of the socket that got an id-less {@code err banned}, set on the event loop before that socket's
     * close 4003 is seen, so the tick reports the ban first even when the close is polled before the frame's task
     * runs (code review 2 O2).
     */
    private volatile int bannedGen = Integer.MIN_VALUE;
    /**
     * The player's Mojang chat certificate, in memory only, keyed by session UUID and reused until Mojang's
     * {@code refreshedAfter} (PLAN 2026-12-02 rev 2 Amendment 6). Filled on the sign-in thread; dropped on the client
     * thread when the relay refuses the key ({@code key}, {@code key-expired}).
     */
    private final PlayerKeys.Cache certificates = new PlayerKeys.Cache();

    // Client-thread state.
    private final LongSupplier clock;
    private final ChatLifecycle life;
    private final ChatSendTracker tracker = new ChatSendTracker();
    private final ChatPartyFeed feed = new ChatPartyFeed();
    private final ChatLineBuffer waiting = new ChatLineBuffer();
    /** The channel typed chat is locked to (a bare /cp or /cg); reset on the netty thread at a new connection. */
    private final ChatChannelLock channel = new ChatChannelLock();
    private ChatSocket socket;
    private String selfName;
    private String selfUuid;
    private boolean globalSent;
    private String urlFor;
    private String base = "";
    private String ws;
    private ChatLifecycle.Socket loggedState = ChatLifecycle.Socket.CLOSED;
    private boolean loggedStop;

    private final ChatSocket.Listener frames = new ChatSocket.Listener() {
        @Override
        public void onText(ChatSocket s, final String text) {
            final PlaybackGate.Ticket ticket = PlaybackGate.ticket(); // the moment the frame arrived
            final int gen = s.generation();
            if (isBan(ChatProtocol.parse(text))) {
                bannedGen = gen;
            }
            FeatureTasks.schedule(ticket, () -> {
                ClientSettings c = settings();
                print(onFrame(gen, text, c.chatParty, c.chatGlobal));
            });
        }
    };

    /**
     * {@code clock}: milliseconds on a monotonic clock. Nothing here compares with the relay's epoch times: a ticket
     * lives the relay's ttl from its arrival ({@link ChatLifecycle}), so a skewed wall clock cannot shorten it.
     */
    ChatRelay(LongSupplier clock) {
        this.clock = clock;
        this.life = new ChatLifecycle(clock, new Random());
    }

    // ------------------------------------------------------------------ events

    /** Netty thread: a new server connection (login done). Sign-in waits 5 s from here. */
    public void onServerConnect(ServerConnectEvent event) {
        connection.incrementAndGet();
        connectedAt = monotonic();
        inWorld = false;
        channel.reset(); // a new server: typed chat is normal chat again
    }

    public void onClientTick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) {
            return;
        }
        ClientSettings c = settings();
        boolean world = mc.theWorld != null && mc.thePlayer != null;
        inWorld = world;
        resolve(c.chatUrl);
        boolean usable = ws != null;
        boolean party = usable && c.chatParty;
        boolean global = usable && c.chatGlobal;
        long mono = monotonic();
        long since = connectedAt < 0 ? 0 : mono - connectedAt;
        UUID self = selfId(mc);

        boolean closedForPlayback = poll(party, global, self);
        ChatAuthClient.Result r = authResult.getAndSet(null);
        if (r != null) {
            onAuthResult(r);
        }

        ChatLifecycle.Action a = decide(mc.getNetHandler(), HypixelContext.isOnHypixel(), world, since,
                PlaybackGate.muted() || closedForPlayback, party, global);
        switch (a) {
            case AUTH:
                signIn(mc);
                break;
            case CONNECT:
                closeSocket();
                socket = ChatSocket.open(ws, life.ticket(), life.generation(), PlaybackGate::muted, frames);
                DiagLog.log("chat: connect gen=" + life.generation());
                break;
            case DISCONNECT:
                closeSocket();
                DiagLog.log("chat: disconnect");
                break;
            default:
                break;
        }
        if (online()) {
            if (global != globalSent && socket.send(ChatProtocol.global(global))) {
                globalSent = global;
            }
            List<String> members = feed.poll(party ? PartyRosterWatch.roster() : null, self, PartyRosterWatch.now());
            if (members != null) {
                socket.send(ChatProtocol.party(members));
            }
        }
        print(life.pollNotice());
        for (String line : tracker.expire(clock.getAsLong())) {
            print(line);
        }
        flush(mc);
        logState();
    }

    // ------------------------------------------------------------------ commands (client thread)

    /**
     * A {@code /cp} or {@code /cg} message: the lines to print now (the echo comes with the ack). {@code channelOn}
     * is that channel's setting. Nothing is sent while offline, with the channel off, or over
     * {@link ChatProtocol#MAX_TEXT_CHARS} characters ({@link ChatLines#TOO_LONG}).
     */
    public List<String> say(ChatProtocol.Channel channel, String text, boolean channelOn) {
        if (!channelOn) {
            return Collections.singletonList(channel == ChatProtocol.Channel.GLOBAL ? ChatLines.GLOBAL_OFF
                    : ChatLines.PARTY_OFF);
        }
        if (ChatProtocol.textTooLong(channel, text)) {
            return Collections.singletonList(ChatLines.TOO_LONG); // the relay would refuse it as "bad"
        }
        if (!online()) {
            DiagLog.log("chat: say offline state=" + life.socket() + " socket="
                    + (socket == null ? "none" : socket.describe()));
            // Before the first link of a session is up (sign-in waits 5 s after joining), say so instead of "offline".
            boolean connecting = ws != null && !life.stopped() && life.failures() == 0;
            return Collections.singletonList(connecting ? ChatLines.CONNECTING : ChatLines.OFFLINE);
        }
        ChatSendTracker.Sent sent = tracker.send(channel, text, clock.getAsLong());
        if (sent == null) {
            return Collections.singletonList(ChatLines.errorNotice("bad"));
        }
        boolean written = socket.send(sent.frame); // no ack within 3 s prints "Not sent"
        DiagLog.log("chat: say id=" + sent.id + " written=" + written);
        return Collections.emptyList();
    }

    /** A bare {@code /cp} or {@code /cg}: locks typed chat to the channel, or leaves it. The line to print. */
    public String toggleChannel(ChatProtocol.Channel ch, boolean channelOn) {
        return channel.toggle(ch, channelOn);
    }

    /** The channel typed chat is locked to, or null. */
    public ChatProtocol.Channel lockedChannel() {
        return channel.locked();
    }

    /**
     * A line submitted from the chat screen that is not a client command. True when a channel lock took it: it then
     * goes to that channel (or a "not sent" line prints) and must never reach the server. A locked line is never let
     * through to Hypixel, even offline: text meant for a private channel must not land in public chat. With the
     * channel's setting off the lock ends and the line says so. Nothing is taken while a recording plays.
     */
    public boolean typed(String line) {
        if (PlaybackGate.muted()) {
            return false;
        }
        ChatProtocol.Channel ch = channel.route(line);
        if (ch == null) {
            return false;
        }
        ClientSettings c = settings();
        boolean on = ch == ChatProtocol.Channel.GLOBAL ? c.chatGlobal : c.chatParty;
        if (!on) {
            channel.reset();
            print(ch == ChatProtocol.Channel.GLOBAL ? ChatLines.GLOBAL_OFF : ChatLines.PARTY_OFF);
            print(ChatLines.channelLeft(ch));
            return true;
        }
        print(say(ch, line.trim(), true));
        return true;
    }

    /** {@code /cobblify chat ...} ({@code args} after {@code chat}): the lines to print now. */
    public List<String> admin(String[] args) {
        ChatAdminArgs.Parsed p = ChatAdminArgs.parse(args);
        switch (p.kind) {
            case WHOAMI:
                return ChatAdminArgs.whoami(selfUuid());
            case ERROR:
                return Collections.singletonList(p.error);
            default:
                if (p.frame == null) {
                    return Collections.singletonList(ChatLines.errorNotice("bad"));
                }
                if (!online()) {
                    return Collections.singletonList(ChatLines.OFFLINE);
                }
                socket.send(p.frame);
                return Collections.emptyList();
        }
    }

    // ------------------------------------------------------------------ frames (client thread)

    /** The lines one server frame gives; nothing for a stale socket, a malformed frame or a channel that is off. */
    List<String> onFrame(int gen, String text, boolean partyOn, boolean globalOn) {
        if (gen != life.generation()) {
            return Collections.emptyList();
        }
        ChatProtocol.Frame f = ChatProtocol.parse(text);
        long now = clock.getAsLong();
        if (!(f instanceof ChatProtocol.Msg)) {
            DiagLog.log("chat: frame " + (f == null ? "unknown" : f.getClass().getSimpleName()));
        }
        if (f instanceof ChatProtocol.Welcome) {
            selfName = ((ChatProtocol.Welcome) f).name;
            selfUuid = ((ChatProtocol.Welcome) f).uuid;
        } else if (f instanceof ChatProtocol.Msg) {
            ChatProtocol.Msg m = (ChatProtocol.Msg) f;
            boolean on = m.channel == ChatProtocol.Channel.GLOBAL ? globalOn : partyOn;
            if (on) {
                return Collections.singletonList(ChatLines.line(m.channel, m.name, m.text));
            }
        } else if (f instanceof ChatProtocol.Ack) {
            ChatProtocol.Ack ack = (ChatProtocol.Ack) f;
            return tracker.onAck(ack.id, ack.n, selfName, now);
        } else if (isBan(f)) {
            life.onBanned(gen); // its notice is the lifecycle's one notice; the close 4003 that follows adds none
        } else if (f instanceof ChatProtocol.Err) {
            ChatProtocol.Err err = (ChatProtocol.Err) f;
            return tracker.onErr(err.id, err.code);
        } else if (f instanceof ChatProtocol.Admin) {
            return Collections.singletonList(ChatAdminArgs.reply(f));
        }
        return Collections.emptyList();
    }

    // ------------------------------------------------------------------ internals (client thread)

    /**
     * On Hypixel for the lifecycle: the server data says Hypixel ({@code hypixelServer}, from
     * {@link HypixelContext#isOnHypixel()}) and the play connection is open, the check Party Roster and Session Stats
     * make. The server data alone is not enough: 1.8.9 never clears it on disconnect, so it still says Hypixel at the
     * title screen and the server list.
     */
    static boolean onHypixel(NetHandlerPlayClient net, boolean hypixelServer) {
        NetworkManager nm = net == null ? null : net.getNetworkManager();
        return hypixelServer && nm != null && nm.isChannelOpen();
    }

    /** One lifecycle decision from this tick's connection state ({@code net}: {@code mc.getNetHandler()}). */
    ChatLifecycle.Action decide(NetHandlerPlayClient net, boolean hypixelServer, boolean world, long since,
                                boolean muted, boolean party, boolean global) {
        return life.tick(onHypixel(net, hypixelServer), world, since, muted, party, global);
    }

    /**
     * Reports the socket's open and end to the lifecycle. True when it ended because a recording played: the caller
     * then ticks as muted, which drops it without counting a failure.
     */
    boolean poll(boolean party, boolean global, UUID self) {
        ChatSocket s = socket;
        if (s == null) {
            return false;
        }
        int gen = s.generation();
        if (gen != life.generation()) {
            closeSocket(); // the lifecycle already let it go
            return false;
        }
        if (s.opened() && life.socket() == ChatLifecycle.Socket.CONNECTING) {
            life.onOpen(gen);
            List<String> members = feed.onConnect(party ? PartyRosterWatch.roster() : null, self,
                    PartyRosterWatch.now());
            s.send(ChatProtocol.hello(members, global));
            globalSent = global;
        }
        if (!s.ended()) {
            return false;
        }
        socket = null;
        if (s.refusedStatus() > 0) {
            DiagLog.log("chat: refused status=" + s.refusedStatus());
            life.onRefused(gen, s.refusedStatus());
            return false;
        }
        if (s.closedForPlayback()) {
            DiagLog.log("chat: closed for playback");
            return true;
        }
        DiagLog.log("chat: closed code=" + s.closeCode());
        if (bannedGen == gen) {
            life.onBanned(gen);
        }
        life.onClosed(gen, s.closeCode());
        return false;
    }

    /**
     * A sign-in result, on the client thread: logged (outcome, status, the relay's refusal code and the proof's short
     * failure reason only; {@link ChatAuthClient.Result#toString}), the
     * certificate cache dropped when the relay refused the key, and the lifecycle told (the ticket lives the relay's
     * {@code ttl}).
     */
    void onAuthResult(ChatAuthClient.Result r) {
        DiagLog.log("chat: sign-in " + r);
        if (r.outcome == ChatAuthClient.Outcome.OK) {
            selfName = r.name;
            selfUuid = r.uuid;
        } else if (r.outcome == ChatAuthClient.Outcome.REJECTED && ("key".equals(r.code)
                || "key-expired".equals(r.code))) {
            certificates.drop(); // a clock far off or a revoked key: the next attempt asks Mojang for a new one
        }
        life.onAuthResult(r);
    }

    /** An id-less {@code err banned}: the relay banned this account and closes with 4003 next. */
    private static boolean isBan(ChatProtocol.Frame f) {
        return f instanceof ChatProtocol.Err && ((ChatProtocol.Err) f).id == null
                && "banned".equals(((ChatProtocol.Err) f).code);
    }

    /** Starts one sign-in on the sign-in thread; its result is picked up by a later tick. */
    private void signIn(final Minecraft mc) {
        final String name = mc.getSession() == null ? null : mc.getSession().getUsername();
        final String uuid = mc.getSession() == null ? null : ChatProtocol.normalizeUuid(mc.getSession().getPlayerID());
        final String url = base;
        final int epoch = connection.get();
        DiagLog.log("chat: sign-in start");
        try {
            AUTH.execute(signInTask(() -> new ChatAuthClient(url).authenticate(name,
                    MOJANG.prover(uuid, () -> mc.getSession().getToken(), certificates, MojangKeys.baked(),
                            DiagLog::log, System::currentTimeMillis),
                    () -> connection.get() == epoch && inWorld)));
        } catch (RejectedExecutionException e) {
            authResult.set(ChatAuthClient.Result.failed(ChatAuthClient.Outcome.UNAVAILABLE, 0));
        }
    }

    /**
     * The sign-in thread's task: runs {@code attempt} and hands its result to the client tick. Anything it throws,
     * an {@code Error} included (say a {@code NoSuchMethodError} from a patched library), is reported as
     * {@code UNAVAILABLE}, so the lifecycle backs off and retries instead of waiting for a result forever.
     */
    Runnable signInTask(final Supplier<ChatAuthClient.Result> attempt) {
        return () -> {
            ChatAuthClient.Result r;
            try {
                r = attempt.get();
                if (r == null) {
                    r = ChatAuthClient.Result.failed(ChatAuthClient.Outcome.UNAVAILABLE, 0);
                }
            } catch (Throwable t) {
                DiagLog.log("chat: sign-in failed " + t.getClass().getSimpleName());
                r = ChatAuthClient.Result.failed(ChatAuthClient.Outcome.UNAVAILABLE, 0);
            }
            authResult.set(r);
        };
    }

    private boolean online() {
        return socket != null && life.socket() == ChatLifecycle.Socket.OPEN && socket.isOpen();
    }

    private void closeSocket() {
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }

    /** The relay URLs for the {@code chatUrl} override (re-read only when it changes). */
    private void resolve(String override) {
        String o = override == null ? "" : override;
        if (o.equals(urlFor)) {
            return;
        }
        urlFor = o;
        base = ChatUrl.resolve(o);
        ws = base.isEmpty() ? null : ChatUrl.ws(base);
        DiagLog.log("chat: relay " + (ws == null ? "none" : "set"));
    }

    private static UUID selfId(Minecraft mc) {
        GameProfile p = mc.getSession() == null ? null : mc.getSession().getProfile();
        return p == null ? null : p.getId();
    }

    /** The own UUID: from the relay's welcome, else the session's. */
    String selfUuid() {
        if (selfUuid != null) {
            return selfUuid;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.getSession() == null) {
            return null;
        }
        return ChatProtocol.normalizeUuid(mc.getSession().getPlayerID());
    }

    private void print(List<String> lines) {
        for (String l : lines) {
            print(l);
        }
    }

    private void print(String line) {
        if (line == null) {
            return;
        }
        waiting.add(line, monotonic());
        flush(Minecraft.getMinecraft());
    }

    private void flush(Minecraft mc) {
        boolean player = mc != null && mc.thePlayer != null;
        for (String l : waiting.drain(monotonic(), player)) {
            mc.thePlayer.addChatMessage(ModChat.mark(new ChatComponentText(l)));
        }
    }

    private void logState() {
        if (life.socket() != loggedState) {
            loggedState = life.socket();
            DiagLog.log("chat: state " + loggedState + " failures=" + life.failures());
        }
        if (life.stopped() && !loggedStop) {
            loggedStop = true;
            DiagLog.log("chat: stopped for this session");
        }
    }

    private static ClientSettings settings() {
        return BedwarsQol.config != null ? BedwarsQol.config : DEFAULTS;
    }

    private static long monotonic() {
        return System.nanoTime() / 1_000_000L;
    }

    // ------------------------------------------------------------------ tests

    int generation() {
        return life.generation();
    }

    ChatSendTracker tracker() {
        return tracker;
    }

    String selfName() {
        return selfName;
    }

    ChatSocket socketForTest() {
        return socket;
    }

    void useSocketForTest(ChatSocket s) {
        socket = s;
    }

    ChatSocket.Listener listenerForTest() {
        return frames;
    }

    ChatLifecycle lifecycleForTest() {
        return life;
    }

    PlayerKeys.Cache certificatesForTest() {
        return certificates;
    }

    /** The sign-in result waiting for the next tick, or null. */
    ChatAuthClient.Result pendingAuthResultForTest() {
        return authResult.get();
    }
}
