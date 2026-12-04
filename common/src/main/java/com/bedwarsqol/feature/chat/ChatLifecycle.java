package com.bedwarsqol.feature.chat;

import com.bedwarsqol.stats.ChatAuthClient;

import java.util.Random;
import java.util.function.LongSupplier;

/**
 * When Cobblify Chat authenticates, connects and disconnects (TASK C5, C6, C8; PLAN 2026-12-01 "ChatLifecycle",
 * Amendments 8, 11, 19). A pure state machine on an injected clock (monotonic milliseconds in production) and an
 * injected random source for the jitter. Client-thread state.
 *
 * <p>A ticket is kept for the {@code ttl} the relay reports with it (the ticket ends with the player certificate, so
 * it can be under 12 h; PLAN 2026-12-02 Amendment 13), at most {@link #TICKET_LIFE_MS} (12 h), less
 * {@link #TICKET_MARGIN_MS}, measured on this clock from the moment it arrives. The relay's {@code exp} is an epoch
 * time on the relay's clock and is not compared with this one, so a client clock that is hours off neither loops the
 * sign-in nor keeps a ticket past the relay's end. A ticket with no more than the margin left counts as a failure
 * (backoff). Should the relay expire a ticket sooner, it says so with close 4001 or a {@code /ws} 401, and both
 * re-authenticate.
 *
 * <p>Each {@link #tick} returns one action for the caller to perform:
 * <ul>
 *   <li>{@link Action#AUTH}: only on Hypixel, in a world, at least {@link #AUTH_AFTER_CONNECT_MS} after the server
 *       connect, with no valid ticket, not muted, Party or Global on, one attempt at a time. Report the result to
 *       {@link #onAuthResult}.</li>
 *   <li>{@link Action#CONNECT}: on Hypixel with a valid ticket ({@link #ticket()}) and Party or Global on. Tag the
 *       socket with {@link #generation()} and report its events with that number; events of any other generation
 *       are ignored.</li>
 *   <li>{@link Action#DISCONNECT}: at once while muted, with both toggles off, or when the ticket expires;
 *       {@link #LEAVE_GRACE_MS} after leaving Hypixel; and whenever the session is stopped.</li>
 * </ul>
 *
 * <p>Failures back off: {@link #BACKOFF_MIN_MS} doubling to {@link #BACKOFF_MAX_MS}, each delay times a random
 * factor in [0.8, 1.2], reset after {@link #STABLE_MS} connected. Some answers stop chat for this game session, with
 * at most one notice ({@link #pollNotice}): close 4003, 4009, 1008, 1009; {@code /ws} 403; three refusals in a row of
 * fresh tickets; a ban at {@code /auth/finish}; Mojang refusing the account.
 *
 * <p>Close codes: 4001 drops the ticket and re-authenticates (after a backoff step); 4003 stops with
 * {@link ChatLines#UNAVAILABLE}, or adds nothing after {@link #onBanned} already stopped with {@link ChatLines#BANNED}; 4009 stops with {@link ChatLines#OTHER_GAME}; 1008 and 1009 stop without a notice;
 * anything else backs off. {@code /ws} statuses: 401 drops the ticket and re-authenticates (a ticket that never
 * opened a socket counts towards the three); 403 stops with {@link ChatLines#UNAVAILABLE}; 426, 429, 503 and the rest
 * back off.
 */
public final class ChatLifecycle {

    public static final long AUTH_AFTER_CONNECT_MS = 5_000L;
    public static final long LEAVE_GRACE_MS = 30_000L;
    public static final long BACKOFF_MIN_MS = 1_000L;
    public static final long BACKOFF_MAX_MS = 300_000L;
    public static final double JITTER = 0.2;
    public static final long STABLE_MS = 60_000L;
    public static final int MAX_TICKET_REFUSALS = 3;
    /** A ticket is treated as expired this long before its expiry. */
    public static final long TICKET_MARGIN_MS = 60_000L;
    /** The longest a relay ticket lives (server/chat-worker {@code TICKET_TTL_MS}, 12 h); a longer ttl is held here. */
    public static final long TICKET_LIFE_MS = 12L * 3600_000L;

    /** What to do now. */
    public enum Action { IDLE, AUTH, CONNECT, DISCONNECT }

    /** The socket as far as this lifecycle knows. */
    public enum Socket { CLOSED, CONNECTING, OPEN }

    private final LongSupplier clock;
    private final Random random;

    private Socket socket = Socket.CLOSED;
    private int generation;
    private long openedAt;

    private String ticket;
    private long ticketValidUntil;
    private boolean ticketOpened;
    private boolean authInFlight;
    private int ticketRefusals;

    private int failures;
    private long nextAttemptAt;

    private long offHypixelSince = -1;
    private boolean stopped;
    private String notice;

    public ChatLifecycle(LongSupplier clock, Random random) {
        this.clock = clock;
        this.random = random;
    }

    /**
     * One decision.
     *
     * @param onHypixel            connected to Hypixel
     * @param inWorld              a world is loaded
     * @param sinceServerConnectMs milliseconds since the last server connect
     * @param muted                a Rewind recording plays
     * @param partyOn              the Party Chat setting
     * @param globalOn             the Global Chat setting
     */
    public Action tick(boolean onHypixel, boolean inWorld, long sinceServerConnectMs, boolean muted, boolean partyOn,
                       boolean globalOn) {
        long now = clock.getAsLong();
        if (onHypixel) {
            offHypixelSince = -1;
        } else if (offHypixelSince < 0) {
            offHypixelSince = now;
        }
        boolean wanted = partyOn || globalOn;
        if (ticket != null && now >= ticketValidUntil) {
            ticket = null;
        }

        if (socket != Socket.CLOSED) {
            boolean gone = !onHypixel && now - offHypixelSince >= LEAVE_GRACE_MS;
            if (stopped || muted || !wanted || ticket == null || gone) {
                closeLocally();
                return Action.DISCONNECT;
            }
            if (socket == Socket.OPEN && failures > 0 && now - openedAt >= STABLE_MS) {
                failures = 0;
            }
            return Action.IDLE;
        }

        if (stopped || !onHypixel || muted || !wanted || now < nextAttemptAt) {
            return Action.IDLE;
        }
        if (ticket == null) {
            if (authInFlight || !inWorld || sinceServerConnectMs < AUTH_AFTER_CONNECT_MS) {
                return Action.IDLE;
            }
            authInFlight = true;
            return Action.AUTH;
        }
        socket = Socket.CONNECTING;
        generation++;
        return Action.CONNECT;
    }

    // ------------------------------------------------------------------ results and events

    /** The result of the attempt {@link Action#AUTH} started. */
    public void onAuthResult(ChatAuthClient.Result r) {
        if (!authInFlight || r == null) {
            return;
        }
        authInFlight = false;
        long now = clock.getAsLong();
        switch (r.outcome) {
            case OK: {
                long life = Math.min(r.ttl, TICKET_LIFE_MS) - TICKET_MARGIN_MS;
                if (life <= 0) {
                    backoff(now); // ends within the margin: not a usable ticket
                    return;
                }
                ticket = r.ticket;
                ticketValidUntil = now + life;
                ticketOpened = false;
                return;
            }
            case BANNED:
                stop(ChatLines.BANNED);
                return;
            case JOIN_REFUSED:
                stop(ChatLines.ACCOUNT);
                return;
            case MUTED:
            case DISCARDED:
                return; // not a failure: the moment passed; the timing rules decide the next attempt
            default:
                backoff(now); // REJECTED, UNAVAILABLE, JOIN_UNAVAILABLE
        }
    }

    /** The socket of {@code gen} finished its handshake. */
    public void onOpen(int gen) {
        if (gen != generation || socket != Socket.CONNECTING) {
            return;
        }
        socket = Socket.OPEN;
        openedAt = clock.getAsLong();
        ticketOpened = true;
        ticketRefusals = 0;
    }

    /** The socket of {@code gen} closed with {@code code} (1006 when no close frame arrived or it never connected). */
    public void onClosed(int gen, int code) {
        if (gen != generation || socket == Socket.CLOSED) {
            return;
        }
        socket = Socket.CLOSED;
        long now = clock.getAsLong();
        switch (code) {
            case ChatProtocol.CLOSE_EXPIRED:
                ticket = null;
                backoff(now);
                return;
            case ChatProtocol.CLOSE_REFUSED:
                stop(ChatLines.UNAVAILABLE);
                return;
            case ChatProtocol.CLOSE_REPLACED:
                stop(ChatLines.OTHER_GAME);
                return;
            case ChatProtocol.CLOSE_FLOOD:
            case ChatProtocol.CLOSE_TOO_BIG:
                stop(null);
                return;
            default:
                backoff(now);
        }
    }

    /**
     * The relay said the socket of {@code gen} is banned (an id-less {@code err banned}, sent just before close 4003):
     * stop for this session with {@link ChatLines#BANNED}, so the close that follows adds no second notice (code
     * review 2 O2).
     */
    public void onBanned(int gen) {
        if (gen != generation) {
            return;
        }
        stop(ChatLines.BANNED);
    }

    /** The upgrade of {@code gen} was answered with HTTP {@code status} instead of 101. */
    public void onRefused(int gen, int status) {
        if (gen != generation || socket == Socket.CLOSED) {
            return;
        }
        socket = Socket.CLOSED;
        long now = clock.getAsLong();
        if (status == 401) {
            if (!ticketOpened) {
                ticketRefusals++;
            }
            ticket = null;
            if (ticketRefusals >= MAX_TICKET_REFUSALS) {
                stop(ChatLines.UNAVAILABLE);
                return;
            }
            backoff(now);
        } else if (status == 403) {
            stop(ChatLines.UNAVAILABLE);
        } else {
            backoff(now);
        }
    }

    // ------------------------------------------------------------------ state

    /** The generation of the socket the last {@link Action#CONNECT} asked for. */
    public int generation() {
        return generation;
    }

    /** The ticket to connect with, or null. In memory only; never log it. */
    public String ticket() {
        return ticket;
    }

    public Socket socket() {
        return socket;
    }

    public boolean authInFlight() {
        return authInFlight;
    }

    /** Chat is off for this game session. */
    public boolean stopped() {
        return stopped;
    }

    /** The one notice a stop gave, once; null otherwise. */
    public String pollNotice() {
        String n = notice;
        notice = null;
        return n;
    }

    public int failures() {
        return failures;
    }

    /** No attempt (auth or connect) before this time. */
    public long nextAttemptAt() {
        return nextAttemptAt;
    }

    /** The delay after the {@code failures}-th failure in a row: the doubling step times a factor in [0.8, 1.2]. */
    long backoffDelay(int failures) {
        int k = Math.max(1, Math.min(failures, 20));
        long step = Math.min(BACKOFF_MIN_MS << (k - 1), BACKOFF_MAX_MS);
        double factor = 1.0 + (random.nextDouble() * 2.0 - 1.0) * JITTER;
        return Math.round(step * factor);
    }

    private void backoff(long now) {
        failures++;
        nextAttemptAt = now + backoffDelay(failures);
    }

    private void stop(String line) {
        if (stopped) {
            return;
        }
        stopped = true;
        notice = line;
        ticket = null;
    }

    /** We drop the socket ourselves: events from it are stale from now on. */
    private void closeLocally() {
        socket = Socket.CLOSED;
        generation++;
    }
}
