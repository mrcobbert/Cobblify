package com.bedwarsqol.feature.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Cobblify Chat's wire format: JSON text frames, the same shapes as the relay Worker's {@code src/protocol.js} and
 * its shared fixture {@code server/chat-worker/test/fixtures/frames.json} (PLAN 2026-12-01 "ChatProtocol",
 * Amendments 4, 7, 21, 29).
 *
 * <ul>
 *   <li>Client to server: {@link #hello}, {@link #party}, {@link #global}, {@link #say} and the admin frames. Each
 *       encoder returns the JSON text, or null when the arguments are not a frame the server accepts or the frame
 *       would be over {@link #MAX_FRAME_BYTES} (party lists are cut to fit first).</li>
 *   <li>Server to client: {@link #parse} gives a {@link Frame} or null for anything malformed. It never throws.
 *       Names must match {@code [A-Za-z0-9_]{1,16}}; frames with any other name are dropped.</li>
 *   <li>UUIDs are 32 lowercase hex characters without dashes, on the way out and the way in.</li>
 *   <li>Timestamps are epoch milliseconds.</li>
 * </ul>
 *
 * Gson 2.2.4 API only (the Forge and Lunar builds ship it).
 */
public final class ChatProtocol {

    public static final int MAX_FRAME_BYTES = 1024;
    public static final int MAX_PARTY = 20;
    public static final int MAX_TEXT_CHARS = 100;
    public static final int MAX_BAN_HOURS = 8760;

    /** Ticket expired: re-authenticate, then connect. */
    public static final int CLOSE_EXPIRED = 4001;
    /** Banned, or the kill switch is on. */
    public static final int CLOSE_REFUSED = 4003;
    /** A newer connection for the same UUID took over. */
    public static final int CLOSE_REPLACED = 4009;
    /** Sustained flood. */
    public static final int CLOSE_FLOOD = 1008;
    /** A frame over {@link #MAX_FRAME_BYTES}. */
    public static final int CLOSE_TOO_BIG = 1009;

    /** Server frames are about 1 KB at most; anything far bigger is not parsed at all. */
    private static final int MAX_PARSE_CHARS = 16 * 1024;
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern UUID_PLAIN = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern UUID_DASHED =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern CODE = Pattern.compile("[a-z][a-z-]{0,31}");

    private ChatProtocol() {}

    /** The two chat channels. */
    public enum Channel {
        PARTY("p"), GLOBAL("g");

        private final String wire;

        Channel(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        /** The channel for {@code "p"} or {@code "g"}, otherwise null. */
        public static Channel fromWire(String s) {
            for (Channel c : values()) {
                if (c.wire.equals(s)) {
                    return c;
                }
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ names and UUIDs

    /** A Minecraft name: {@code [A-Za-z0-9_]{1,16}}. */
    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /** 32 lowercase hex characters, or null. Accepts the dashed form in any case (as the Worker does). */
    public static String normalizeUuid(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim().toLowerCase(Locale.ROOT);
        if (UUID_PLAIN.matcher(s).matches()) {
            return s;
        }
        if (UUID_DASHED.matcher(s).matches()) {
            return s.replace("-", "");
        }
        return null;
    }

    /** The canonical (undashed, lowercase) form of {@code id}, or null. */
    public static String undashed(UUID id) {
        return id == null ? null : id.toString().replace("-", "").toLowerCase(Locale.ROOT);
    }

    /** The dashed form of any accepted UUID string, or null. */
    public static String dashed(String value) {
        String s = normalizeUuid(value);
        if (s == null) {
            return null;
        }
        return s.substring(0, 8) + "-" + s.substring(8, 12) + "-" + s.substring(12, 16) + "-" + s.substring(16, 20)
                + "-" + s.substring(20);
    }

    // ------------------------------------------------------------------ client to server

    /** {@code {t:"hello", party:[…], global}}; a null party is an empty list. */
    public static String hello(List<String> party, boolean global) {
        List<String> list = uuidList(party);
        while (true) {
            JsonObject o = frame("hello");
            o.add("party", array(list));
            o.addProperty("global", global);
            String out = fit(o);
            if (out != null || list.isEmpty()) {
                return out;
            }
            list.remove(list.size() - 1);
        }
    }

    /** {@code {t:"party", m:[…]}}; a null list is an empty list. */
    public static String party(List<String> members) {
        List<String> list = uuidList(members);
        while (true) {
            JsonObject o = frame("party");
            o.add("m", array(list));
            String out = fit(o);
            if (out != null || list.isEmpty()) {
                return out;
            }
            list.remove(list.size() - 1);
        }
    }

    /** {@code {t:"global", on}}. */
    public static String global(boolean on) {
        JsonObject o = frame("global");
        o.addProperty("on", on);
        return fit(o);
    }

    /**
     * True when {@code text} is over {@link #MAX_TEXT_CHARS} code points after the relay's cleaning for that channel:
     * NFKC, then {@link ChatLines#plain} (Party) or {@link ChatLines#globalText} (Global, which counts only the Latin
     * text the relay keeps). On Party the relay also caps combining marks, so for text heavy with them this can say too
     * long where the relay would not; Global removes every combining mark, so there the two agree. Null is not too
     * long.
     */
    public static boolean textTooLong(Channel ch, String text) {
        if (text == null) {
            return false;
        }
        String s = ch == Channel.GLOBAL ? ChatLines.globalText(text)
                : ChatLines.plain(Normalizer.normalize(text, Normalizer.Form.NFKC));
        return s.codePointCount(0, s.length()) > MAX_TEXT_CHARS;
    }

    /** {@code {t:"say", ch, id, text}}, or null without a channel or text, with a negative id, or over the cap. */
    public static String say(Channel ch, int id, String text) {
        if (ch == null || id < 0 || text == null) {
            return null;
        }
        JsonObject o = frame("say");
        o.addProperty("ch", ch.wire());
        o.addProperty("id", id);
        o.addProperty("text", text);
        return fit(o);
    }

    /** {@code {t:"admin", op:"ban", name, hours?}}; null hours is permanent. Hours are 1 to {@link #MAX_BAN_HOURS}. */
    public static String adminBan(String name, Integer hours) {
        if (!validName(name) || hours != null && (hours < 1 || hours > MAX_BAN_HOURS)) {
            return null;
        }
        JsonObject o = admin("ban");
        o.addProperty("name", name);
        if (hours != null) {
            o.addProperty("hours", hours);
        }
        return fit(o);
    }

    /** {@code {t:"admin", op:"unban", name}}. */
    public static String adminUnban(String name) {
        if (!validName(name)) {
            return null;
        }
        JsonObject o = admin("unban");
        o.addProperty("name", name);
        return fit(o);
    }

    /** {@code {t:"admin", op:"kill", on}}. */
    public static String adminKill(boolean on) {
        JsonObject o = admin("kill");
        o.addProperty("on", on);
        return fit(o);
    }

    private static JsonObject frame(String t) {
        JsonObject o = new JsonObject();
        o.addProperty("t", t);
        return o;
    }

    private static JsonObject admin(String op) {
        JsonObject o = frame("admin");
        o.addProperty("op", op);
        return o;
    }

    private static JsonArray array(List<String> list) {
        JsonArray a = new JsonArray();
        for (String s : list) {
            a.add(new JsonPrimitive(s));
        }
        return a;
    }

    /** The JSON text, or null when it is over {@link #MAX_FRAME_BYTES} as UTF-8. */
    private static String fit(JsonObject o) {
        String s = o.toString();
        return s.getBytes(StandardCharsets.UTF_8).length <= MAX_FRAME_BYTES ? s : null;
    }

    /** Normalized, de-duplicated UUIDs in input order, at most {@link #MAX_PARTY}; invalid entries dropped. */
    private static List<String> uuidList(List<String> in) {
        Set<String> out = new LinkedHashSet<String>();
        if (in != null) {
            for (String v : in) {
                String u = normalizeUuid(v);
                if (u != null) {
                    out.add(u);
                    if (out.size() == MAX_PARTY) {
                        break;
                    }
                }
            }
        }
        return new ArrayList<String>(out);
    }

    // ------------------------------------------------------------------ server to client

    /** A parsed server frame. Immutable. {@link #toJson} gives its canonical JSON (known fields only). */
    public abstract static class Frame {
        private Frame() {}

        /** The frame's {@code t}. */
        public abstract String type();

        public abstract JsonObject toJson();

        @Override
        public String toString() {
            return "Frame(" + type() + ")"; // never the text, names or UUIDs (DiagLog-safe)
        }
    }

    /** {@code {t:"welcome", uuid, name}}: the server's verified identity for this socket. */
    public static final class Welcome extends Frame {
        public final String uuid;
        public final String name;

        Welcome(String uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }

        @Override
        public String type() {
            return "welcome";
        }

        @Override
        public JsonObject toJson() {
            JsonObject o = frame("welcome");
            o.addProperty("uuid", uuid);
            o.addProperty("name", name);
            return o;
        }
    }

    /** {@code {t:"msg", ch, uuid, name, text, ts}}: a message from someone else; name and UUID from their ticket. */
    public static final class Msg extends Frame {
        public final Channel channel;
        public final String uuid;
        public final String name;
        public final String text;
        public final long ts;

        Msg(Channel channel, String uuid, String name, String text, long ts) {
            this.channel = channel;
            this.uuid = uuid;
            this.name = name;
            this.text = text;
            this.ts = ts;
        }

        @Override
        public String type() {
            return "msg";
        }

        @Override
        public JsonObject toJson() {
            JsonObject o = frame("msg");
            o.addProperty("ch", channel.wire());
            o.addProperty("uuid", uuid);
            o.addProperty("name", name);
            o.addProperty("text", text);
            o.addProperty("ts", ts);
            return o;
        }
    }

    /** {@code {t:"ack", id, n}}: our {@code say} {@code id} reached {@code n} players. */
    public static final class Ack extends Frame {
        public final int id;
        public final int n;

        Ack(int id, int n) {
            this.id = id;
            this.n = n;
        }

        @Override
        public String type() {
            return "ack";
        }

        @Override
        public JsonObject toJson() {
            JsonObject o = frame("ack");
            o.addProperty("id", id);
            o.addProperty("n", n);
            return o;
        }
    }

    /** {@code {t:"err", id?, code}}; {@code id} is null when the error is not about a {@code say}. */
    public static final class Err extends Frame {
        public final Integer id;
        public final String code;

        Err(Integer id, String code) {
            this.id = id;
            this.code = code;
        }

        @Override
        public String type() {
            return "err";
        }

        @Override
        public JsonObject toJson() {
            JsonObject o = frame("err");
            if (id != null) {
                o.addProperty("id", id);
            }
            o.addProperty("code", code);
            return o;
        }
    }

    /** {@code {t:"admin", ok, text}}: the answer to an owner command. */
    public static final class Admin extends Frame {
        public final boolean ok;
        public final String text;

        Admin(boolean ok, String text) {
            this.ok = ok;
            this.text = text;
        }

        @Override
        public String type() {
            return "admin";
        }

        @Override
        public JsonObject toJson() {
            JsonObject o = frame("admin");
            o.addProperty("ok", ok);
            o.addProperty("text", text);
            return o;
        }
    }

    /** One server frame, or null when it is malformed, of an unknown type, or carries an invalid name. */
    public static Frame parse(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_PARSE_CHARS) {
            return null;
        }
        try {
            JsonElement el = new JsonParser().parse(text);
            if (el == null || !el.isJsonObject()) {
                return null;
            }
            return frameOf(el.getAsJsonObject());
        } catch (RuntimeException e) {
            return null;
        } catch (StackOverflowError e) {
            return null; // absurd nesting
        }
    }

    private static Frame frameOf(JsonObject o) {
        String t = string(o, "t");
        if (t == null) {
            return null;
        }
        switch (t) {
            case "welcome": {
                String uuid = normalizeUuid(string(o, "uuid"));
                String name = string(o, "name");
                return uuid != null && validName(name) ? new Welcome(uuid, name) : null;
            }
            case "msg": {
                Channel ch = Channel.fromWire(string(o, "ch"));
                String uuid = normalizeUuid(string(o, "uuid"));
                String name = string(o, "name");
                String body = string(o, "text");
                Long ts = integer(o.get("ts"), 0, MAX_SAFE_INTEGER);
                if (ch == null || uuid == null || !validName(name) || body == null || ts == null) {
                    return null;
                }
                return new Msg(ch, uuid, name, body, ts);
            }
            case "ack": {
                Long id = integer(o.get("id"), 0, Integer.MAX_VALUE);
                Long n = integer(o.get("n"), 0, Integer.MAX_VALUE);
                return id != null && n != null ? new Ack(id.intValue(), n.intValue()) : null;
            }
            case "err": {
                String code = string(o, "code");
                if (code == null || !CODE.matcher(code).matches()) {
                    return null;
                }
                if (!o.has("id")) {
                    return new Err(null, code);
                }
                Long id = integer(o.get("id"), 0, Integer.MAX_VALUE);
                return id != null ? new Err(id.intValue(), code) : null;
            }
            case "admin": {
                JsonElement ok = o.get("ok");
                String body = string(o, "text");
                if (ok == null || !ok.isJsonPrimitive() || !ok.getAsJsonPrimitive().isBoolean() || body == null) {
                    return null;
                }
                return new Admin(ok.getAsBoolean(), body);
            }
            default:
                return null;
        }
    }

    /** A JSON string member, or null when absent or not a string. */
    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            return null;
        }
        return e.getAsString();
    }

    /** A JSON number that is a whole number in {@code [min, max]}, or null. */
    private static Long integer(JsonElement e, long min, long max) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        BigDecimal d;
        try {
            d = new BigDecimal(e.getAsString());
        } catch (NumberFormatException ex) {
            return null;
        }
        if (d.signum() != 0 && d.stripTrailingZeros().scale() > 0) {
            return null;
        }
        if (d.compareTo(BigDecimal.valueOf(min)) < 0 || d.compareTo(BigDecimal.valueOf(max)) > 0) {
            return null;
        }
        return d.longValueExact();
    }
}
