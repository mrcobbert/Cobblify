package com.bedwarsqol.stats;

import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpRetryException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cobblify Chat sign-in (TASK 2026-12-02 S2; PLAN 2026-12-02 rev 2 Amendments 1, 5, 7, 13; earlier PLAN 2026-12-01
 * Amendments 6, 19, 23, 26): one call runs the whole flow and returns a ticket for the relay's {@code /ws}.
 * <ol>
 *   <li>{@code POST /auth/start} gives a signed nonce; its 40-hex part is {@code nonceHex}.</li>
 *   <li>The epoch check (the client thread's connection epoch and in-world flag) runs, then the {@link Prover} makes
 *       the proof for {@code nonceHex} (Mojang's player certificate and signed profile, and a signature by the
 *       certificate key: {@code MojangKeyClient} and {@code PlayerKeys}), then the epoch check runs again; a changed
 *       epoch drops the attempt.</li>
 *   <li>{@code POST /auth/finish} with {@link #finishBody} gives {@code {ticket, uuid, name, exp, ttl}}.</li>
 * </ol>
 *
 * <p>The player's access token never reaches this class or the relay: the prover holds it and uses it only for the
 * certificate request. Nothing here logs; {@link Result#toString} leaves the ticket out and shows only the relay's
 * refusal code or the proof's short failure reason ({@link Result#reason}). One {@link PlaybackGate} permit covers
 * start, the prover's requests and finish: it is handed to the prover, each connection is attached and the permit
 * re-checked before each request. While a recording plays, or
 * once entry aborts the permit, the outcome is {@link Outcome#MUTED}. Blocking: call it off the client thread.
 */
public final class ChatAuthClient {

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int MAX_BODY_CHARS = 8192;
    private static final Pattern NONCE = Pattern.compile("([0-9a-f]{40})\\.[^\\s]{1,200}");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_.-]{1,1024}");
    /** The relay's refusal codes are short lower-case words ({@code key-expired}); anything else is not kept. */
    private static final Pattern CODE = Pattern.compile("[a-z-]{1,24}");
    /** A proof failure's reason: one short line of letters, digits, spaces and {@code ._-}; anything else is dropped. */
    private static final Pattern REASON = Pattern.compile("[A-Za-z0-9 ._-]{1,64}");

    /**
     * Makes the proof for one nonce, under the sign-in's one permit: attach every connection to {@code permit} and
     * call {@code permit.check()} before each request; never admit or end it.
     */
    public interface Prover {
        Proof proof(String nonceHex, PlaybackGate.Permit permit)
                throws ProofException, PlaybackGate.PlaybackMutedException;
    }

    /**
     * The proof could not be made: {@code refused} when Mojang will not give this account a chat key (certificate
     * 401/403, or no session), otherwise unavailable (retry later).
     */
    public static final class ProofException extends Exception {
        public final boolean refused;

        public ProofException(boolean refused, String message) {
            super(message);
            this.refused = refused;
        }
    }

    /** The {@code /auth/finish} fields besides the nonce. Immutable; {@link #toString} shows none of them. */
    public static final class Proof {
        public final String uuid;
        public final String key;
        public final long keyExpires;
        public final String keySig;
        public final String sig;
        public final String texturesValue;
        public final String texturesSignature;

        public Proof(String uuid, String key, long keyExpires, String keySig, String sig, String texturesValue,
                     String texturesSignature) {
            this.uuid = uuid;
            this.key = key;
            this.keyExpires = keyExpires;
            this.keySig = keySig;
            this.sig = sig;
            this.texturesValue = texturesValue;
            this.texturesSignature = texturesSignature;
        }

        @Override
        public String toString() {
            return "ChatAuthClient.Proof";
        }
    }

    /** How an attempt ended. {@code ChatLifecycle} maps each one to an action. */
    public enum Outcome {
        /** A ticket. */
        OK,
        /** A recording plays (or started): nothing more was requested. */
        MUTED,
        /** The epoch changed around the proof: the attempt or its result was dropped. */
        DISCARDED,
        /** {@code /auth/finish} 400 or 401: the relay refused the proof ({@link Result#code} says why). */
        REJECTED,
        /** The relay was unreachable, or answered something else (502, 503, a network error, junk). */
        UNAVAILABLE,
        /** {@code /auth/finish} 403: this account is banned from Cobblify Chat. */
        BANNED,
        /** Mojang's certificate or profile could not be had right now (429, 5xx, network, a malformed answer). */
        JOIN_UNAVAILABLE,
        /** Mojang refused this account a chat key (certificate 401/403), or the session or name is invalid. */
        JOIN_REFUSED
    }

    /** One attempt's result. Immutable; {@link #toString} never shows the ticket. */
    public static final class Result {
        public final Outcome outcome;
        /** The relay ticket ({@link Outcome#OK} only). Keep it in memory; never log it. */
        public final String ticket;
        public final String uuid;
        public final String name;
        /** Ticket expiry, epoch ms on the relay's clock. */
        public final long exp;
        /** Milliseconds the ticket had left when the relay issued it ({@link Outcome#OK} only). */
        public final long ttl;
        /** The HTTP status behind a failure, or 0. */
        public final int status;
        /** The relay's refusal code for {@link Outcome#REJECTED} ({@code nonce}, {@code key}, ...), or null. */
        public final String code;
        /**
         * Why the proof failed ({@link Outcome#JOIN_UNAVAILABLE}/{@link Outcome#JOIN_REFUSED}), or null: which Mojang
         * request and its HTTP status or exception class ({@code certificate HTTP 429}, {@code profile HTTP 404},
         * {@code certificate SSLHandshakeException}), or {@code blank token} / {@code bad uuid}. Built only from fixed
         * words, statuses and class names (never a token, key, name or UUID), and kept only when it is short plain
         * text ({@link #REASON}).
         */
        public final String reason;

        private Result(Outcome outcome, String ticket, String uuid, String name, long exp, long ttl, int status,
                       String code, String reason) {
            this.outcome = outcome;
            this.ticket = ticket;
            this.uuid = uuid;
            this.name = name;
            this.exp = exp;
            this.ttl = ttl;
            this.status = status;
            this.code = code;
            this.reason = reason;
        }

        public static Result ok(String ticket, String uuid, String name, long exp, long ttl) {
            return new Result(Outcome.OK, ticket, uuid, name, exp, ttl, 200, null, null);
        }

        public static Result failed(Outcome outcome, int status) {
            return failed(outcome, status, null);
        }

        public static Result failed(Outcome outcome, int status, String code) {
            return new Result(outcome, null, null, null, 0L, 0L, status, code, null);
        }

        /** A proof failure with its short reason (dropped unless it is short plain text). */
        static Result proofFailed(Outcome outcome, String reason) {
            String kept = reason != null && REASON.matcher(reason).matches() ? reason : null;
            return new Result(outcome, null, null, null, 0L, 0L, 0, null, kept);
        }

        /** The one DiagLog line: outcome, then the status, the relay's code and the proof's reason when set. */
        @Override
        public String toString() {
            return "ChatAuthClient.Result(" + outcome + (status != 0 ? ", " + status : "")
                    + (code != null ? ", " + code : "") + (reason != null ? ", " + reason : "") + ")";
        }
    }

    private final String base;

    /** {@code base} from {@code ChatUrl} (no trailing slash needed). */
    public ChatAuthClient(String base) {
        if (base == null || base.trim().isEmpty()) {
            throw new IllegalArgumentException("no chat URL");
        }
        String b = base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        this.base = b;
    }

    /**
     * Runs start, the proof and finish. {@code name} (the session's player name) must be valid; the relay takes the
     * name Mojang signed, not this one. {@code epochCheck} is true while the decision to authenticate still holds
     * (same server connection, still in a world); it is read just before and just after the proof. Never throws.
     */
    public Result authenticate(String name, Prover prover, BooleanSupplier epochCheck) {
        if (!ChatProtocol.validName(name) || prover == null || epochCheck == null) {
            return Result.failed(Outcome.JOIN_REFUSED, 0);
        }
        PlaybackGate.Permit permit;
        try {
            permit = PlaybackGate.global().admit();
        } catch (PlaybackGate.PlaybackMutedException muted) {
            return Result.failed(Outcome.MUTED, 0);
        }
        try {
            return flow(prover, epochCheck, permit);
        } catch (PlaybackGate.PlaybackMutedException muted) {
            return Result.failed(Outcome.MUTED, 0);
        } catch (IOException e) {
            return permit.aborted() ? Result.failed(Outcome.MUTED, 0) : Result.failed(Outcome.UNAVAILABLE, 0);
        } catch (RuntimeException e) {
            return permit.aborted() ? Result.failed(Outcome.MUTED, 0) : Result.failed(Outcome.UNAVAILABLE, 0);
        } finally {
            permit.end();
        }
    }

    private Result flow(Prover prover, BooleanSupplier epochCheck, PlaybackGate.Permit permit) throws IOException {
        // 1. the nonce
        Reply start = post("/auth/start", "{}", permit);
        if (start.status != 200) {
            return Result.failed(Outcome.UNAVAILABLE, start.status);
        }
        String nonce = string(start.json, "nonce");
        String nonceHex = nonceHex(nonce);
        if (nonceHex == null) {
            return Result.failed(Outcome.UNAVAILABLE, start.status);
        }

        // 2. the proof, with the epoch checked on both sides
        if (!epochCheck.getAsBoolean()) {
            return Result.failed(Outcome.DISCARDED, 0);
        }
        permit.check();
        Proof proof;
        try {
            proof = prover.proof(nonceHex, permit);
        } catch (ProofException e) {
            return Result.proofFailed(e.refused ? Outcome.JOIN_REFUSED : Outcome.JOIN_UNAVAILABLE, e.getMessage());
        } catch (RuntimeException e) {
            return permit.aborted() ? Result.failed(Outcome.MUTED, 0)
                    : Result.proofFailed(Outcome.JOIN_UNAVAILABLE, "proof " + e.getClass().getSimpleName());
        }
        if (proof == null) {
            return Result.failed(Outcome.JOIN_UNAVAILABLE, 0);
        }
        if (!epochCheck.getAsBoolean()) {
            return Result.failed(Outcome.DISCARDED, 0);
        }

        // 3. the ticket
        Reply finish = post("/auth/finish", finishBody(nonce, proof), permit);
        switch (finish.status) {
            case 200:
                return ticket(finish.json);
            case 400:
            case 401:
                return Result.failed(Outcome.REJECTED, finish.status, code(finish.json));
            case 403:
                return Result.failed(Outcome.BANNED, finish.status);
            default:
                return Result.failed(Outcome.UNAVAILABLE, finish.status);
        }
    }

    /**
     * The {@code /auth/finish} body, in the relay's field order: {@code {nonce, uuid, key, keyExpires, keySig, sig,
     * textures: {value, signature}}}. The shared fixture pins these exact bytes.
     */
    public static String finishBody(String nonce, Proof p) {
        JsonObject body = new JsonObject();
        body.addProperty("nonce", nonce);
        body.addProperty("uuid", p.uuid);
        body.addProperty("key", p.key);
        body.addProperty("keyExpires", p.keyExpires);
        body.addProperty("keySig", p.keySig);
        body.addProperty("sig", p.sig);
        JsonObject textures = new JsonObject();
        textures.addProperty("value", p.texturesValue);
        textures.addProperty("signature", p.texturesSignature);
        body.add("textures", textures);
        return body.toString();
    }

    /** The nonce's 40-hex part (before the first {@code .}), or null when the nonce is malformed. */
    static String nonceHex(String nonce) {
        if (nonce == null) {
            return null;
        }
        Matcher m = NONCE.matcher(nonce);
        return m.matches() ? m.group(1) : null;
    }

    /** The relay's refusal code when it is one of its short lower-case words, else null. */
    private static String code(JsonObject json) {
        String c = string(json, "code");
        return c != null && CODE.matcher(c).matches() ? c : null;
    }

    private static Result ticket(JsonObject json) {
        String ticket = string(json, "ticket");
        String uuid = ChatProtocol.normalizeUuid(string(json, "uuid"));
        String name = string(json, "name");
        Long exp = number(json, "exp");
        Long ttl = number(json, "ttl");
        if (ticket == null || !TICKET.matcher(ticket).matches() || uuid == null || !ChatProtocol.validName(name)
                || exp == null || exp <= 0 || ttl == null || ttl <= 0) {
            return Result.failed(Outcome.UNAVAILABLE, 200);
        }
        return Result.ok(ticket, uuid, name, exp, ttl);
    }

    private static Long number(JsonObject json, String key) {
        JsonElement e = json == null ? null : json.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        try {
            return e.getAsLong();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** A response: its status and, for a JSON object body, the object (else null). */
    private static final class Reply {
        final int status;
        final JsonObject json;

        Reply(int status, JsonObject json) {
            this.status = status;
            this.json = json;
        }
    }

    /** One POST: opens and attaches the connection, re-checks the permit, then sends. Redirects are not followed. */
    private Reply post(String path, String json, PlaybackGate.Permit permit) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
        permit.attach(conn);
        try {
            conn.setRequestMethod("POST");
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Cobblify ChatAuthClient");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            Tls.apply(conn);
            permit.check();
            byte[] out = json.getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(out);
            } finally {
                os.close();
            }
            int status;
            try {
                status = conn.getResponseCode();
            } catch (HttpRetryException e) {
                status = e.responseCode();
            }
            if (status == 200) {
                return new Reply(status, object(read(conn.getInputStream())));
            }
            if (status == 400 || status == 401) {
                return new Reply(status, object(read(conn.getErrorStream()))); // {code}, kept for the log
            }
            return new Reply(status, null);
        } catch (IOException e) {
            throw permit.failure(e);
        } finally {
            conn.disconnect();
        }
    }

    private static JsonObject object(String body) {
        if (body == null) {
            return null;
        }
        try {
            JsonElement el = new JsonParser().parse(body);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        } catch (StackOverflowError e) {
            return null;
        }
    }

    private static String string(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            return null;
        }
        return e.getAsString();
    }

    /** At most {@link #MAX_BODY_CHARS}; a longer body is junk (null). */
    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(512);
        Reader r = new InputStreamReader(in, StandardCharsets.UTF_8);
        try {
            char[] buf = new char[1024];
            int n;
            while ((n = r.read(buf)) != -1) {
                sb.append(buf, 0, n);
                if (sb.length() > MAX_BODY_CHARS) {
                    return null;
                }
            }
        } finally {
            r.close();
        }
        return sb.toString();
    }
}
