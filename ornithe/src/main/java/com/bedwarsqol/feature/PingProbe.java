package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.ping.PingGate;
import com.bedwarsqol.feature.ping.PingSchedule;
import com.bedwarsqol.feature.ping.StatusPing;
import com.bedwarsqol.hud.TabHudGate;
import com.bedwarsqol.rewind.watch.HudPlayback;
import com.bedwarsqol.rewind.watch.RewindPlayback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.NetworkManager;

import java.lang.ref.WeakReference;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Measures the Ping HUD's latency with a vanilla server-list status ping (PLAN 2026-12-04-ping): Hypixel game servers
 * list every player at 1 ms in the tab list, so the tab value is useless in games.
 *
 * <p>The client tick reads the gate ({@link PingGate}) and asks {@link PingSchedule} whether a probe is due; a due
 * probe goes to one daemon thread, which opens a plain JDK socket (no proxy, no Netty) to the game connection's own
 * remote address (already resolved: no DNS), runs {@link StatusPing#measure} with a 3 s connect timeout and every
 * read bounded by 3 s or what is left of a 6 s deadline, whichever is less, and closes it. Nothing is sent on the game connection. DiagLog gets a once-a-minute summary of counts
 * and timings only. Schedule state is touched only on the client thread.
 */
public final class PingProbe {

    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int READ_TIMEOUT_MS = 3_000;
    private static final long DEADLINE_NANOS = 6_000_000_000L;

    private static final PingSchedule SCHEDULE = new PingSchedule();
    private static final BlockingQueue<Job> JOBS = new ArrayBlockingQueue<Job>(1);
    private static final AtomicReference<Result> RESULT = new AtomicReference<Result>();

    private static long lastDrawnAt = Long.MIN_VALUE;
    private static WeakReference<NetworkManager> connection = new WeakReference<NetworkManager>(null);
    private static int connectionId;
    private static int nextConnectionId;
    private static boolean workerStarted;

    private PingProbe() {
    }

    private static final class Job {
        final int connectionId;
        final InetSocketAddress address;
        final String host;
        final int port;

        Job(int connectionId, InetSocketAddress address, String host, int port) {
            this.connectionId = connectionId;
            this.address = address;
            this.host = host;
            this.port = port;
        }
    }

    private static final class Result {
        final int connectionId;
        final boolean ok;
        final int rttMs;
        /** When the worker finished, on {@link #now()}'s clock. */
        final long completedAt;

        Result(int connectionId, boolean ok, int rttMs) {
            this.connectionId = connectionId;
            this.ok = ok;
            this.rttMs = rttMs;
            this.completedAt = now();
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** The Ping HUD drew live this frame (BedwarsHudRenderer, client thread). */
    public static void drawn() {
        lastDrawnAt = now();
    }

    /** The measured value to show, or -1 (see {@link PingSchedule#reading}). */
    public static int reading() {
        return SCHEDULE.reading(now());
    }

    /** Update: Fast (1) or Normal (anything else). */
    public static boolean fast(ClientSettings cfg) {
        return cfg != null && cfg.pingUpdate == ClientSettings.PING_UPDATE_FAST;
    }

    /** Client tick: drain a finished probe, then maybe start the next one. */
    public static void onClientTick() {
        long now = now();
        Result r = RESULT.getAndSet(null);
        if (r != null) SCHEDULE.finish(now, r.completedAt, r.connectionId, r.ok, r.rttMs);

        Minecraft mc = Minecraft.getMinecraft();
        ClientSettings cfg = BedwarsQol.config;
        NetHandlerPlayClient net = mc == null ? null : mc.getNetHandler();
        NetworkManager nm = net == null ? null : net.getNetworkManager();
        int id = connectionIdOf(nm);
        ServerData server = mc == null ? null : mc.getCurrentServerData();
        SocketAddress remote = nm == null ? null : nm.getRemoteAddress();
        InetSocketAddress inet = remote instanceof InetSocketAddress ? (InetSocketAddress) remote : null;
        StatusPing.HostPort hp = server == null ? null : StatusPing.hostPort(server.serverIP);

        PingGate.Inputs in = new PingGate.Inputs();
        in.now = now;
        in.lastDrawnAt = lastDrawnAt;
        in.moduleOn = cfg != null && cfg.pingEnabled;
        if (mc != null && mc.gameSettings != null) {
            in.hideGui = mc.gameSettings.hideGUI;
            in.debugInfo = mc.gameSettings.showDebugInfo;
            in.tabKeyDown = mc.gameSettings.keyBindPlayerList != null && mc.gameSettings.keyBindPlayerList.isKeyDown();
        }
        in.tabHidesHud = TabHudGate.hidesHud();
        in.cleanView = HudPlayback.hidesEveryHud();
        in.menuOpen = mc != null && mc.currentScreen != null && !(mc.currentScreen instanceof GuiChat);
        in.inWorld = mc != null && mc.theWorld != null && mc.thePlayer != null;
        in.singleplayer = mc != null && mc.isSingleplayer();
        in.lan = server != null && server.isOnLAN();
        in.hasServerData = server != null && hp != null;
        in.channelOpen = nm != null && nm.isChannelOpen();
        in.resolvedAddress = inet != null && inet.getAddress() != null && !inet.isUnresolved();
        in.rewindPlaying = RewindPlayback.active();

        boolean fast = fast(cfg);
        if (SCHEDULE.tick(now, PingGate.open(in), id, fast)) {
            startWorker();
            Job job = new Job(id, new InetSocketAddress(inet.getAddress(), inet.getPort()), hp.host, hp.port);
            if (!JOBS.offer(job)) SCHEDULE.finish(now, id, false, -1); // cannot happen: one in flight
        }
        String summary = SCHEDULE.takeSummary(now);
        if (summary != null) DiagLog.log(summary);
    }

    /** A stable id per game connection (0: none); a new NetworkManager is a new connection. */
    private static int connectionIdOf(NetworkManager nm) {
        if (nm == null) return 0;
        if (connection.get() != nm) {
            connection = new WeakReference<NetworkManager>(nm);
            connectionId = ++nextConnectionId == 0 ? ++nextConnectionId : nextConnectionId;
        }
        return connectionId;
    }

    private static void startWorker() {
        if (workerStarted) return;
        workerStarted = true;
        Thread t = new Thread(PingProbe::loop, "Cobblify-Ping");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        while (true) {
            Job job;
            try {
                job = JOBS.take();
            } catch (InterruptedException e) {
                return;
            }
            RESULT.set(run(job));
        }
    }

    private static Result run(Job job) {
        Socket s = new Socket(Proxy.NO_PROXY);
        try {
            long deadline = System.nanoTime() + DEADLINE_NANOS;
            s.setTcpNoDelay(true);
            s.connect(job.address, CONNECT_TIMEOUT_MS);
            s.setSoTimeout(READ_TIMEOUT_MS);
            // every blocking read waits at most the per-read limit or what is left of the 6 s deadline
            int ms = StatusPing.measure(s.getInputStream(), s.getOutputStream(), job.host, job.port,
                    System.currentTimeMillis(), System::nanoTime, deadline,
                    left -> s.setSoTimeout(Math.min(READ_TIMEOUT_MS, left)));
            return new Result(job.connectionId, true, ms);
        } catch (Throwable t) {
            return new Result(job.connectionId, false, -1);
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
                // closing a failed socket
            }
        }
    }
}
