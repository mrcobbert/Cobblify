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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cobblify Chat sign-in (TASK C5; PLAN 2026-12-01 "ChatAuthClient", Amendments 1, 6, 11, 19, 23, 26): one call runs
 * the whole flow and returns a ticket for the relay's {@code /ws}.
 * <ol>
 *   <li>{@code POST /auth/start} gives a signed nonce; its 40-hex part is {@code nonceHex}.</li>
 *   <li>A fresh 16-byte salt per attempt; {@code serverId = sha1hex("cobblify-chat:" + nonceHex + ":" + salt)}, so
 *       the relay cannot choose the serverId the player joins.</li>
 *   <li>The epoch check (the client thread's connection epoch and in-world flag) runs, then the {@link Joiner} makes
 *       the Mojang join with that serverId, then the epoch check runs again; a changed epoch drops the attempt.</li>
 *   <li>{@code POST /auth/finish} with {@code {name, nonce, salt}} gives {@code {ticket, uuid, name, exp}}.</li>
 * </ol>
 *
 * <p>The player's access token never reaches this class: the joiner (Ornithe, authlib) holds it and is handed only
 * the serverId. Nothing here logs; {@link Result#toString} leaves the ticket out. One {@link PlaybackGate} permit
 * covers start, join and finish; each connection is attached and the permit re-checked before each request and
 * before the join. While a recording plays, or once entry aborts the permit, the outcome is {@link Outcome#MUTED}.
 * Blocking: call it off the client thread.
 */
public final class ChatAuthClient {

    /** The serverId hash prefix (the Worker's {@code SERVER_ID_PREFIX}). */
    public static final String SERVER_ID_PREFIX = "cobblify-chat:";

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int MAX_BODY_CHARS = 8192;
    private static final int SALT_BYTES = 16;
    private static final Pattern NONCE = Pattern.compile("([0-9a-f]{40})\\.[^\\s]{1,200}");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_.-]{1,1024}");

    /** Makes the Mojang join for a serverId. The Ornithe side implements it with authlib and the session token. */
    public interface Joiner {
        void join(String serverId) throws JoinException;
    }

    /** The join failed: {@code unavailable} (retry later) or refused (authlib's other authentication failures). */
    public static final class JoinException extends Exception {
        public final boolean unavailable;

        public JoinException(boolean unavailable, String message) {
            super(message);
            this.unavailable = unavailable;
        }
    }

    /** How an attempt ended. {@code ChatLifecycle} maps each one to an action. */
    public enum Outcome {
        /** A ticket. */
        OK,
        /** A recording plays (or started): nothing more was requested. */
        MUTED,
        /** The epoch changed around the join: the attempt or its result was dropped. */
        DISCARDED,
        /** {@code /auth/finish} 400 or 401 (bad or expired nonce, or Mojang did not see the join). */
        REJECTED,
        /** The relay or Mojang was unreachable, or answered something else (502, 503, a network error, junk). */
        UNAVAILABLE,
        /** {@code /auth/finish} 403: this account is banned from Cobblify Chat. */
        BANNED,
        /** The Mojang join could not be made right now (authlib {@code AuthenticationUnavailableException}). */
        JOIN_UNAVAILABLE,
        /** Mojang refused this account (authlib's other {@code AuthenticationException}s), or its name is invalid. */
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
        /** The HTTP status behind a failure, or 0. */
        public final int status;

        private Result(Outcome outcome, String ticket, String uuid, String name, long exp, int status) {
            this.outcome = outcome;
            this.ticket = ticket;
            this.uuid = uuid;
            this.name = name;
            this.exp = exp;
            this.status = status;
        }

        public static Result ok(String ticket, String uuid, String name, long exp) {
            return new Result(Outcome.OK, ticket, uuid, name, exp, 200);
        }

        public static Result failed(Outcome outcome, int status) {
            return new Result(outcome, null, null, null, 0L, status);
        }

        @Override
        public String toString() {
            return "ChatAuthClient.Result(" + outcome + (status != 0 ? ", " + status : "") + ")";
        }
    }

    private final String base;
    private final Random salts;

    /** {@code base} from {@code ChatUrl} (no trailing slash needed). */
    public ChatAuthClient(String base) {
        this(base, new SecureRandom());
    }

    /** With a salt source (tests). */
    ChatAuthClient(String base, Random salts) {
        if (base == null || base.trim().isEmpty()) {
            throw new IllegalArgumentException("no chat URL");
        }
        String b = base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        this.base = b;
        this.salts = salts;
    }

    /**
     * Runs start, join and finish for {@code name} (the session's player name). {@code epochCheck} is true while the
     * decision to authenticate still holds (same server connection, still in a world); it is read just before and
     * just after the join. Never throws.
     */
    public Result authenticate(String name, Joiner joiner, BooleanSupplier epochCheck) {
        if (!ChatProtocol.validName(name) || joiner == null || epochCheck == null) {
            return Result.failed(Outcome.JOIN_REFUSED, 0);
        }
        PlaybackGate.Permit permit;
        try {
            permit = PlaybackGate.global().admit();
        } catch (PlaybackGate.PlaybackMutedException muted) {
            return Result.failed(Outcome.MUTED, 0);
        }
        try {
            return flow(name, joiner, epochCheck, permit);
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

    private Result flow(String name, Joiner joiner, BooleanSupplier epochCheck, PlaybackGate.Permit permit)
            throws IOException {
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

        // 2. the salted serverId and the join, with the epoch checked on both sides
        String salt = salt();
        String serverId = serverId(nonceHex, salt);
        if (!epochCheck.getAsBoolean()) {
            return Result.failed(Outcome.DISCARDED, 0);
        }
        permit.check();
        try {
            joiner.join(serverId);
        } catch (JoinException e) {
            return Result.failed(e.unavailable ? Outcome.JOIN_UNAVAILABLE : Outcome.JOIN_REFUSED, 0);
        } catch (RuntimeException e) {
            return Result.failed(Outcome.JOIN_UNAVAILABLE, 0);
        }
        if (!epochCheck.getAsBoolean()) {
            return Result.failed(Outcome.DISCARDED, 0);
        }

        // 3. the ticket
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("nonce", nonce);
        body.addProperty("salt", salt);
        Reply finish = post("/auth/finish", body.toString(), permit);
        switch (finish.status) {
            case 200:
                return ticket(finish.json);
            case 400:
            case 401:
                return Result.failed(Outcome.REJECTED, finish.status);
            case 403:
                return Result.failed(Outcome.BANNED, finish.status);
            default:
                return Result.failed(Outcome.UNAVAILABLE, finish.status);
        }
    }

    /** {@code lowercase hex SHA-1(SERVER_ID_PREFIX + nonceHex + ":" + salt)}, 40 characters. */
    static String serverId(String nonceHex, String salt) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return hex(sha1.digest((SERVER_ID_PREFIX + nonceHex + ":" + salt).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 missing", e); // every JVM has it
        }
    }

    /** The nonce's 40-hex part (before the first {@code .}), or null when the nonce is malformed. */
    static String nonceHex(String nonce) {
        if (nonce == null) {
            return null;
        }
        Matcher m = NONCE.matcher(nonce);
        return m.matches() ? m.group(1) : null;
    }

    private String salt() {
        byte[] b = new byte[SALT_BYTES];
        salts.nextBytes(b);
        return hex(b);
    }

    private static Result ticket(JsonObject json) {
        String ticket = string(json, "ticket");
        String uuid = ChatProtocol.normalizeUuid(string(json, "uuid"));
        String name = string(json, "name");
        Long exp = null;
        JsonElement e = json == null ? null : json.get("exp");
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
            try {
                exp = e.getAsLong();
            } catch (RuntimeException ignored) {
                exp = null;
            }
        }
        if (ticket == null || !TICKET.matcher(ticket).matches() || uuid == null || !ChatProtocol.validName(name)
                || exp == null || exp <= 0) {
            return Result.failed(Outcome.UNAVAILABLE, 200);
        }
        return Result.ok(ticket, uuid, name, exp);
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
            if (status != 200) {
                return new Reply(status, null);
            }
            return new Reply(status, object(read(conn.getInputStream())));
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

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }
}
