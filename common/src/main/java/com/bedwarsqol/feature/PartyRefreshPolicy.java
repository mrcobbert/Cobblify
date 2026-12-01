package com.bedwarsqol.feature;

/**
 * When to send a {@code hypixel:party_info} request. Pure scheduler: the caller passes the clock
 * ({@code now}, milliseconds from any monotonic source) and sends one request each time
 * {@link #tick} returns true. Single-threaded (the client thread).
 *
 * <p>Rules:
 * <ul>
 *   <li>Nothing before {@code hypixel:hello}, off Hypixel, or while playback is muted. Triggers that
 *       arrive then stay pending and go out once allowed.</li>
 *   <li>Hello, a location change and a party system chat line each trigger a request. At most one
 *       request per {@link #COOLDOWN_MS}; triggers inside the cooldown coalesce into one send at its
 *       end. Once hello has been seen, a request also goes out {@link #POLL_MS} after the last one.</li>
 *   <li>RATE_LIMITED, INTERNAL_SERVER_ERROR or an unknown id for our request: one retry after the
 *       cooldown, then wait for the next trigger or poll.</li>
 *   <li>DISABLED, NO_LONGER_SUPPORTED or INVALID_PACKET_VERSION for two of our requests in a row: no
 *       more requests until {@link #reset()}. A success or any non-terminal error in between starts
 *       the count again; a single terminal error changes nothing else (no retry).</li>
 * </ul>
 *
 * <p>Error frames carry no request id and the cooldown is shared with every mod on the client, so an
 * error counts as ours only while our request is in flight: sent under {@link #COOLDOWN_MS} ago and
 * not yet answered. Any other error frame belongs to another mod and is ignored. Even in flight it
 * may be another mod's (one that asked for v1 just before us), which is why one terminal error is not
 * enough.
 */
public final class PartyRefreshPolicy {

    public static final long COOLDOWN_MS = 5_000L;
    public static final long POLL_MS = 60_000L;

    private boolean helloSeen;
    private boolean disabled;
    private boolean pending;       // a trigger is waiting for the cooldown
    private boolean retryPending;  // our last request failed with a retryable error
    private boolean sentOnce;
    private long lastSentAt;
    private boolean awaitingReply; // our last request has not been answered yet
    private boolean lastWasRetry;  // our last request was itself the retry
    private int terminalInARow;    // terminal errors for our requests since the last other outcome

    public void onHello() {
        helloSeen = true;
        pending = true;
    }

    public void onLocation() {
        pending = true;
    }

    public void onPartyChatSignal() {
        pending = true;
    }

    /** Every decoded {@code party_info} reply, ours or another mod's. {@code null} is ignored. */
    public void onReply(HypixelPartyCodec.Reply reply, long now) {
        if (reply == null) return;
        boolean ours = ownInFlight(now);
        awaitingReply = false;
        boolean terminal = !reply.success && isTerminal(reply.errorId);
        if (!terminal) terminalInARow = 0;
        if (reply.success || !ours) return;
        if (terminal) {
            if (++terminalInARow < 2) return;
            disabled = true;
            pending = false;
            retryPending = false;
        } else if (!lastWasRetry) {
            retryPending = true;
        }
    }

    /** True when a request should be sent now; the caller then sends exactly one. */
    public boolean tick(long now, boolean onHypixel, boolean playbackMuted) {
        if (disabled || !helloSeen || !onHypixel || playbackMuted) return false;
        boolean cooled = !sentOnce || now - lastSentAt >= COOLDOWN_MS;
        if (!cooled) return false;
        boolean pollDue = sentOnce && now - lastSentAt >= POLL_MS;
        if (!pending && !retryPending && !pollDue) return false;
        lastWasRetry = retryPending && !pending && !pollDue;
        pending = false;
        retryPending = false;
        sentOnce = true;
        lastSentAt = now;
        awaitingReply = true;
        return true;
    }

    /** Whether a terminal error stopped requests until the next {@link #reset()}. */
    public boolean disabled() {
        return disabled;
    }

    /** Forget everything: a new connection starts from scratch and waits for its hello. */
    public void reset() {
        helloSeen = false;
        disabled = false;
        pending = false;
        retryPending = false;
        sentOnce = false;
        lastSentAt = 0;
        awaitingReply = false;
        lastWasRetry = false;
        terminalInARow = 0;
    }

    private boolean ownInFlight(long now) {
        return awaitingReply && sentOnce && now - lastSentAt < COOLDOWN_MS;
    }

    private static boolean isTerminal(int errorId) {
        return errorId == HypixelPartyCodec.ERROR_DISABLED
                || errorId == HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED
                || errorId == HypixelPartyCodec.ERROR_INVALID_PACKET_VERSION;
    }
}
